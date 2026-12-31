package app.malgyeol.core.database.model

import app.malgyeol.core.common.text.diffWords
import app.malgyeol.core.common.text.toWords

/** 녹음의 어디인가. 끝은 넣지 않는다. */
data class SpokenTime(val startMillis: Long, val endMillis: Long)

/**
 * 보이는 글의 한 토막. 이어 붙이면(사이에 빈칸 하나) 줄의 글이 된다.
 *
 * 고친 글의 시각은 이렇게 정한다. 지어내는 값은 없다.
 * - 그대로 남은 낱말은 엔진이 맞춘 자기 시각을 쓴다.
 * - 바뀐 낱말들은 한 토막으로 묶고, 그 자리에 있던 원래 낱말들의 처음과 끝을 통째로 쓴다. 토막 안을 나누지 않는다.
 * - 원래 낱말 없이 끼워 넣은 글은 언제 말했는지 알 수 없다. [time] 이 null 이다.
 */
data class LineSpan(
    val text: String,
    val time: SpokenTime?,
    val isSpeakerUncertain: Boolean = false,
    val isOverlapped: Boolean = false,
    /** 원문과 다른 글이다. */
    val isEdited: Boolean = false,
    /**
     * 다시 들어 되찾은 단어다. 고친 토막은 언제나 false 다. 되찾은 말은 30초 가까이 이어질 수도 있으므로, 사람이 고친 낱말만 빼고
     * 아직 고치지 않은 나머지는 그대로 표시한다.
     */
    val isRecovered: Boolean = false,
)

fun TranscriptLine.spans(): List<LineSpan> {
    if (text.isEmpty()) return emptyList()
    // 시각을 맞추지 못한 구간은 줄의 처음과 끝밖에 모른다.
    if (words.isEmpty()) return listOf(LineSpan(text, time = null, isEdited = isTextEdited))
    if (!isTextEdited) return words.map { it.toSpan() }
    val shown = text.toWords()
    return diffWords(words.map { it.text }, shown).flatMap { block ->
        val said = words.subList(block.beforeStart, block.beforeEnd)
        when {
            block.isSame -> said.map { it.toSpan() }
            block.afterStart == block.afterEnd -> emptyList()
            else -> listOf(
                LineSpan(
                    text = shown.subList(block.afterStart, block.afterEnd).joinToString(" "),
                    time = if (said.isEmpty()) null else SpokenTime(said.first().startMillis, said.last().endMillis),
                    isSpeakerUncertain = said.any { it.isSpeakerUncertain },
                    isOverlapped = said.any { it.isOverlapped },
                    isEdited = true,
                ),
            )
        }
    }
}

private fun LineWord.toSpan() =
    LineSpan(text, SpokenTime(startMillis, endMillis), isSpeakerUncertain, isOverlapped, isRecovered = isRecovered)

/**
 * 고치던 글 [edited] 의 [cursor] 자리에서 줄을 나눈다. 커서가 낱말 가운데면 그 낱말 앞이다.
 *
 * 앞뒤 어느 쪽이든 원래 단어가 하나도 없게 되거나, 고친 토막의 가운데라 원래 단어의 어디인지 알 수 없으면 null.
 */
fun TranscriptLine.splitAt(edited: String, cursor: Int): LineSplit? {
    val before = edited.take(cursor)
    val cut = if (cursor < edited.length && !edited[cursor].isWhitespace()) before.trimEnd { !it.isWhitespace() }.length else cursor
    val first = edited.take(cut).toWords()
    val second = edited.drop(cut).toWords()
    if (first.isEmpty() || second.isEmpty()) return null
    val word = diffWords(words.map { it.text }, first + second).firstNotNullOfOrNull { block ->
        val into = first.size - block.afterStart
        when {
            first.size !in block.afterStart..block.afterEnd -> null
            block.isSame -> block.beforeStart + into
            into == 0 -> block.beforeStart
            first.size == block.afterEnd -> block.beforeEnd
            block.beforeStart == block.beforeEnd -> block.beforeStart
            else -> null
        }
    }
    if (word == null || word !in 1 until words.size) return null
    return LineSplit(word, first.joinToString(" "), second.joinToString(" "))
}
