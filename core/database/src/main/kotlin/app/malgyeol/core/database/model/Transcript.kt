package app.malgyeol.core.database.model

/** 녹음 하나의 전사 결과. 처리하는 동안에는 지금까지 나온 만큼만 있다. */
data class Transcript(val lines: List<TranscriptLine>, val speakers: List<Speaker>)

/** @property number 이 녹음에서 몇 번째 화자인가. 이름을 붙이지 않았을 때 보여 준다. 1 부터. */
data class Speaker(val id: Long, val number: Int, val name: String?)

data class TranscriptLine(
    val id: Long,
    val startMillis: Long,
    val endMillis: Long,
    val speaker: LineSpeaker,
    /** 고친 글이 있으면 고친 글. 전사하지 못한 구간이면 비어 있다. */
    val text: String,
    /** 원문의 단어. 시각을 맞추지 못한 구간이면 비어 있다. */
    val words: List<LineWord>,
    /** 전사하지 못한 구간. 사람이 글을 적어 넣으면 false 가 된다. */
    val isFailed: Boolean = false,
    /** 모델이 받아 적은 그대로의 글. 전사하지 못한 구간이면 비어 있다. */
    val originalText: String = text,
)

data class LineWord(
    val text: String,
    val startMillis: Long,
    val endMillis: Long,
    /** 이 줄의 화자가 한 말인지 확실하지 않다. */
    val isSpeakerUncertain: Boolean,
    /** 둘 이상이 함께 말하는 자리다. */
    val isOverlapped: Boolean,
)

sealed interface LineSpeaker {
    /** 화자를 아직 나누지 않았다. */
    data object Pending : LineSpeaker

    /** 나눠 봤지만 정할 근거가 없다. */
    data object Unknown : LineSpeaker

    /** 가장 그럴듯한 사람일 뿐이다. 확정된 화자처럼 보여 주지 않는다. */
    data class Likely(val speaker: Speaker) : LineSpeaker

    data class Known(val speaker: Speaker) : LineSpeaker
}
