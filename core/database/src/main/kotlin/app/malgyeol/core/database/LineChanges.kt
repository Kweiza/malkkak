package app.malgyeol.core.database

import app.malgyeol.core.common.text.Swap
import app.malgyeol.core.common.text.locateSwaps
import app.malgyeol.core.database.entity.WordChangeEntity
import app.malgyeol.core.database.model.LineChange

/** 줄의 원문에서 바꿔 적은 자리. 구간이나 전사 전체를 기준으로 적혀 있는 것을 줄로 옮긴 것이다. */
internal class ChangeInLine(val change: WordChangeEntity, val start: Int, val end: Int, val original: String)

/** 시각을 맞추지 못해 구간이 통째로 한 줄인 글에서. 줄의 글은 구간의 글에서 앞뒤 빈칸을 뗀 것이다. */
internal fun List<WordChangeEntity>.inPiece(ordinal: Int, text: String): List<ChangeInLine> {
    val margin = text.length - text.trimStart().length
    return filter { it.piece == ordinal }.map { ChangeInLine(it, it.textStart - margin, it.textEnd - margin, it.original) }
}

/** [first] 번째 단어부터 [words] 로 된 줄에서. 말하는 사람이 바뀌는 자리에 걸친 것은 이 줄에 든 만큼만이다. */
internal fun List<WordChangeEntity>.inWords(first: Int, words: List<String>): List<ChangeInLine> = mapNotNull { change ->
    val from = maxOf(change.firstWord ?: return@mapNotNull null, first)
    val last = minOf(change.lastWord ?: return@mapNotNull null, first + words.size - 1)
    if (from > last) return@mapNotNull null
    val start = words.take(from - first).sumOf { it.length + 1 }
    val length = words.subList(from - first, last - first + 1).sumOf { it.length + 1 } - 1
    ChangeInLine(change, start, start + length, change.originalFor(from, last))
}

/** 낱말 수가 같으면 낱말끼리 짝을 짓는다. 아니면 나눌 수 없으므로 앞줄이 다 가진다. */
private fun WordChangeEntity.originalFor(from: Int, last: Int): String {
    val said = original.split(' ')
    val begin = checkNotNull(firstWord)
    return when {
        from == begin && last == lastWord -> original
        said.size == checkNotNull(lastWord) - begin + 1 -> said.subList(from - begin, last - begin + 1).joinToString(" ")
        from == begin -> original
        else -> ""
    }
}

/** 사람이 고쳤을 수도 있는 [shown] 에서의 자리로 옮긴다. */
internal fun List<ChangeInLine>.locatedIn(originalText: String, shown: String): List<LineChange> {
    if (isEmpty()) return emptyList()
    val places = locateSwaps(originalText, map { Swap(it.start, it.end, it.original) }, shown)
    return zip(places).mapNotNull { (at, place) ->
        place?.let { LineChange(at.change.ordinal, at.change.word, at.change.original, at.original, it.start, it.end, it.isReverted) }
    }
}
