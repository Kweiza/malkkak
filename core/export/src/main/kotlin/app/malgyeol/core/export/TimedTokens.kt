package app.malgyeol.core.export

import java.text.BreakIterator

/**
 * 글의 한 도막과 그것을 말한 시각.
 *
 * @property word 이 도막이 된 원문의 단어. 고쳐서 새로 생긴 말이면 null.
 * @property spaceBefore false 면 앞 도막에 붙여 쓴다.
 */
internal data class TimedToken(
    val text: String,
    val startMillis: Long,
    val endMillis: Long,
    val word: ExportWord? = null,
    val spaceBefore: Boolean = true,
)

/**
 * 자막으로 나눌 수 있게 [text] 의 어절마다 시각을 붙인다.
 *
 * 원문에 있던 단어는 모델이 낸 시각을 그대로 쓴다. 고쳐서 새로 생긴 말과 시각을 맞추지 못한 말은
 * 시각을 아는 앞뒤 단어 사이를 글자 수대로 나눈다.
 */
internal fun ExportUtterance.timedTokens(text: String): List<TimedToken> {
    val pieces = text.split(Regex("\\s+")).filter(String::isNotEmpty)
    val matches = matchInOrder(pieces, words.map { it.text.trim() })
    val tokens = ArrayList<TimedToken>(pieces.size)
    var known = startMillis
    var index = 0
    while (index < pieces.size) {
        val word = matches[index]?.let(words::get)
        if (word != null) {
            val start = word.startMillis.coerceIn(known, maxOf(known, endMillis))
            known = word.endMillis.coerceIn(start, maxOf(start, endMillis))
            tokens += TimedToken(pieces[index++], start, known, word)
            continue
        }
        val runEnd = (index until pieces.size).firstOrNull { matches[it] != null } ?: pieces.size
        val until = matches.getOrNull(runEnd)?.let { words[it].startMillis } ?: endMillis
        tokens += spread(pieces.subList(index, runEnd), known, maxOf(known, until))
        known = tokens.last().endMillis
        index = runEnd
    }
    return tokens
}

/** [from]..[until] 을 글자 수대로 나눈다. */
private fun spread(pieces: List<String>, from: Long, until: Long): List<TimedToken> {
    val total = pieces.sumOf(String::length).toLong()
    var before = 0L
    return pieces.map { piece ->
        val start = from + (until - from) * before / total
        before += piece.length
        TimedToken(piece, start, from + (until - from) * before / total)
    }
}

/** 견줄 칸이 이보다 많으면 맞추지 않는다. 한 사람이 쉬지 않고 한 시간을 말해도 메모리를 다 쓰지 않게 한다. */
private const val MAX_MATCH_CELLS = 4_000_000L

/** [pieces] 마다 같은 단어의 자리. 순서를 지키며 가장 많이 겹치게 고른다(최장 공통 부분열). */
private fun matchInOrder(pieces: List<String>, words: List<String>): Array<Int?> {
    val matches = arrayOfNulls<Int>(pieces.size)
    var head = 0
    while (head < pieces.size && head < words.size && pieces[head] == words[head]) matches[head] = head++
    var pieceEnd = pieces.size
    var wordEnd = words.size
    while (pieceEnd > head && wordEnd > head && pieces[pieceEnd - 1] == words[wordEnd - 1]) matches[--pieceEnd] = --wordEnd

    val rows = pieceEnd - head
    val columns = wordEnd - head
    if (rows == 0 || columns == 0 || rows.toLong() * columns > MAX_MATCH_CELLS) return matches
    val longest = Array(rows + 1) { IntArray(columns + 1) }
    for (row in rows - 1 downTo 0) for (column in columns - 1 downTo 0) {
        longest[row][column] =
            if (pieces[head + row] == words[head + column]) longest[row + 1][column + 1] + 1
            else maxOf(longest[row + 1][column], longest[row][column + 1])
    }
    var row = 0
    var column = 0
    while (row < rows && column < columns) {
        when {
            pieces[head + row] == words[head + column] -> matches[head + row++] = head + column++
            longest[row + 1][column] >= longest[row][column + 1] -> row++
            else -> column++
        }
    }
    return matches
}

/** 한 줄에 다 안 들어가는 도막을 줄 길이로 자른다. 띄어쓰기가 없는 긴 주소나 다른 언어의 글이다. */
internal fun TimedToken.fitting(columns: Int): List<TimedToken> {
    if (text.columns() <= columns) return listOf(this)
    val parts = mutableListOf(StringBuilder())
    var width = 0
    text.forEachCharacter { character ->
        val added = character.columns()
        if (width + added > columns && width > 0) {
            parts += StringBuilder()
            width = 0
        }
        parts.last().append(character)
        width += added
    }
    return spread(parts.map(StringBuilder::toString), startMillis, endMillis)
        .mapIndexed { index, part -> part.copy(word = word, spaceBefore = index == 0 && spaceBefore) }
}

/** 화면에서 차지하는 너비. 한글과 한자는 두 칸, 로마자와 숫자는 한 칸이다. */
internal fun String.columns(): Int {
    var total = 0
    forEachCharacter { character -> total += if (isWide(character.codePointAt(0))) 2 else 1 }
    return total
}

/** 받침이 따로 적힌 한글이나 이어 붙인 이모지를 반으로 가르지 않는다. */
private inline fun String.forEachCharacter(action: (String) -> Unit) {
    val boundaries = BreakIterator.getCharacterInstance().also { it.setText(this) }
    var start = boundaries.first()
    var end = boundaries.next()
    while (end != BreakIterator.DONE) {
        action(substring(start, end))
        start = end
        end = boundaries.next()
    }
}

private fun isWide(codePoint: Int): Boolean =
    codePoint in 0x1100..0x115F || codePoint in 0x2E80..0xA4CF || codePoint in 0xAC00..0xD7A3 ||
        codePoint in 0xF900..0xFAFF || codePoint in 0xFE30..0xFE6F || codePoint in 0xFF00..0xFF60 ||
        codePoint in 0xFFE0..0xFFE6 || codePoint in 0x1F300..0x1FAFF || codePoint in 0x20000..0x3FFFD
