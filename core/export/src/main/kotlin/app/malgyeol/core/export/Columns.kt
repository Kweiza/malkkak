package app.malgyeol.core.export

import java.text.BreakIterator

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

/** 한 줄에 다 안 들어가는 낱말을 줄 길이로 자른다. 띄어쓰기가 없는 긴 주소나 다른 언어의 글이다. */
internal fun String.cutTo(columns: Int): List<String> {
    if (columns() <= columns) return listOf(this)
    val parts = mutableListOf(StringBuilder())
    var width = 0
    forEachCharacter { character ->
        val added = character.columns()
        if (width + added > columns && width > 0) {
            parts += StringBuilder()
            width = 0
        }
        parts.last().append(character)
        width += added
    }
    return parts.map(StringBuilder::toString)
}
