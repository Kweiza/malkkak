package app.malgyeol.core.database.model

import app.malgyeol.core.common.text.tidy

/** 고친 기록 하나. 되돌려도 기록은 남는다. */
data class TranscriptEdit(val id: Long, val createdAt: Long, val isUndone: Boolean, val change: EditChange)

sealed interface EditChange {
    /** 사람이 글을 고쳤다. */
    data class Text(val change: TextChange) : EditChange

    /** 자주 쓰는 단어를 전사한 글에서 찾아 바꿨다. */
    data class Terms(val changes: List<TextChange>) : EditChange

    /** 받아 적을 때 자주 쓰는 단어로 바꿔 적은 곳을 원래 들린 말로 되돌렸다. */
    data class Reverted(val changes: List<TextChange>) : EditChange

    /** 발화의 화자를 바꿨다. [to] 가 null 이면 「화자 모름」이다. */
    data class Speakers(val lines: List<LinePlace>, val to: Speaker?) : EditChange

    data class Split(val line: LinePlace) : EditChange

    /** 이름이 null 이면 「화자 N」이다. */
    data class Rename(val speaker: Speaker, val from: String?, val to: String?) : EditChange

    data class Merge(val from: Speaker, val into: Speaker) : EditChange

    data class Unmerge(val speaker: Speaker) : EditChange
}

data class LinePlace(val lineId: Long, val startMillis: Long)

data class TextChange(val line: LinePlace, val before: String, val after: String)

/** 이 기록이 건드린 줄. */
val EditChange.lines: List<LinePlace>
    get() = when (this) {
        is EditChange.Text -> listOf(change.line)
        is EditChange.Terms -> changes.map { it.line }
        is EditChange.Reverted -> changes.map { it.line }
        is EditChange.Speakers -> lines
        is EditChange.Split -> listOf(line)
        is EditChange.Rename, is EditChange.Merge, is EditChange.Unmerge -> emptyList()
    }

enum class UndoResult {
    ALL,

    /** 그 뒤에 또 고친 것은 그대로 두었다. */
    PARTLY,

    /** 그 뒤에 모두 또 고쳐서, 또는 이미 되돌려서 되돌릴 것이 없다. */
    NOTHING,
}

/** 발화에 붙일 화자. */
sealed interface SpeakerPick {
    data class Existing(val speakerId: Long) : SpeakerPick

    /** 한 사람으로 묶인 두 사람을 나눌 때 쓴다. */
    data object New : SpeakerPick

    data object Unknown : SpeakerPick

    /** 모델이 고른 대로 되돌린다. */
    data object ByModel : SpeakerPick
}

/** 줄을 나눌 자리. [firstText] 와 [secondText] 는 나눈 뒤 각각 보일 글이다. */
data class LineSplit(
    /** 뒷줄이 시작하는 단어. [TranscriptLine.words] 의 순번. */
    val wordIndex: Int,
    val firstText: String,
    val secondText: String,
)

/** [pick] 이 고른 곳을 원래 들린 말로 되돌린 글. 이미 되돌린 곳은 그대로 둔다. */
fun List<TranscriptLine>.reverting(pick: (LineChange) -> Boolean): List<TextChange> = mapNotNull { line ->
    val picked = if (line.isEditable) line.changes.filter { !it.isReverted && pick(it) } else emptyList()
    if (picked.isEmpty()) return@mapNotNull null
    val after = picked.sortedByDescending { it.start }.fold(line.text) { text, change -> text.replaceRange(change.start, change.end, change.original) }
    TextChange(LinePlace(line.id, line.startMillis), line.text, after.tidy())
}
