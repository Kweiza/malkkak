package app.malgyeol.core.database.model

/** 어느 글을 볼까. */
enum class TranscriptVersion {
    /** 모델이 낸 그대로. 사람이 고친 글과 화자, 나눈 줄, 합친 화자를 모두 빼고 본다. 화자에게 붙인 이름만 남는다. */
    ORIGINAL,

    /** 사람이 고친 것과 자주 쓰는 단어로 바꾼 것까지. */
    CORRECTED,
}

/** 녹음 하나의 전사 결과. 처리하는 동안에는 지금까지 나온 만큼만 있다. */
data class Transcript(
    val lines: List<TranscriptLine>,
    /** 고를 수 있는 화자. 다른 화자에 합친 화자는 빠진다. */
    val speakers: List<Speaker>,
    /** 합친 화자. 남은 화자의 id 로 찾는다. */
    val merged: Map<Long, List<Speaker>> = emptyMap(),
)

/** @property number 이 녹음에서 몇 번째 화자인가. 이름을 붙이지 않았을 때 보여 준다. 1 부터이고, 다른 화자를 합쳐도 바뀌지 않는다. */
data class Speaker(val id: Long, val number: Int, val name: String?)

data class TranscriptLine(
    val id: Long,
    val startMillis: Long,
    val endMillis: Long,
    val speaker: LineSpeaker,
    /** 고친 글이 있으면 고친 글. 전사하지 못한 구간이거나 사람이 지웠으면 비어 있다. */
    val text: String,
    /** 원문의 단어. 시각을 맞추지 못한 구간이면 비어 있다. 글을 고쳤으면 [text] 와 다르다. 맞춰 보려면 [spans] 를 쓴다. */
    val words: List<LineWord>,
    /** 전사하지 못한 구간. 사람이 글을 적어 넣으면 false 가 된다. */
    val isFailed: Boolean = false,
    /** 모델이 받아 적은 그대로의 글. 전사하지 못한 구간이면 비어 있다. */
    val originalText: String = text,
    /** 화자를 모델이 아니라 사람이 정했다. */
    val isSpeakerEdited: Boolean = false,
    /** 받아 적을 때 자주 쓰는 단어로 바꿔 적은 곳. 차례대로다. 사람이 다르게 고쳐 없어진 것은 빠진다. */
    val changes: List<LineChange> = emptyList(),
) {
    val isTextEdited: Boolean get() = text != originalText

    /** 모델이 잘못 받아 적었다고 보고 사람이 지운 줄. */
    val isRemoved: Boolean get() = text.isEmpty() && originalText.isNotEmpty()

    /** 화자를 나누기 전의 줄은 받아 적은 구간일 뿐이라 고친 것을 붙여 둘 자리가 없다. */
    val isEditable: Boolean get() = speaker != LineSpeaker.Pending
}

/**
 * 엔진이 자주 쓰는 단어로 바꿔 적은 곳. 줄의 [TranscriptLine.text] 에서 [start] 부터 [end] 앞까지다.
 *
 * @property id 전사 안에서의 순번. 말하는 사람이 바뀌는 자리에 걸쳤으면 두 줄이 같은 것을 나눠 가진다.
 * @property word 등록한 단어.
 * @property heard 단어를 등록하지 않았으면 나왔을 말.
 * @property original 되돌릴 때 이 줄의 그 자리에 놓을 글. 두 줄이 나눠 가졌을 때만 [heard] 와 다르다.
 * @property isReverted 사람이 이미 원래 들린 말로 되돌렸다.
 */
data class LineChange(
    val id: Int,
    val word: String,
    val heard: String,
    val original: String,
    val start: Int,
    val end: Int,
    val isReverted: Boolean = false,
)

data class LineWord(
    val text: String,
    val startMillis: Long,
    val endMillis: Long,
    /** 이 줄의 화자가 한 말인지 확실하지 않다. 사람이 줄의 화자를 정했으면 언제나 false 다. */
    val isSpeakerUncertain: Boolean,
    /** 둘 이상이 함께 말하는 자리다. */
    val isOverlapped: Boolean,
    /** 겹쳤을 때 함께 말한 사람. 모르면 null. */
    val otherSpeaker: Speaker? = null,
    /** 처음 들을 때 빠져서 다시 들어 되찾았다. 작게 들린 말이라 다른 단어보다 자주 틀린다. */
    val isRecovered: Boolean = false,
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

/** 확정이든 추정이든 이 줄에 붙은 사람. */
val LineSpeaker.person: Speaker?
    get() = when (this) {
        is LineSpeaker.Known -> speaker
        is LineSpeaker.Likely -> speaker
        LineSpeaker.Pending, LineSpeaker.Unknown -> null
    }
