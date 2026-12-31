package app.malgyeol.core.export

import java.time.OffsetDateTime

/** 원문은 모델이 낸 그대로이고, 고친 글은 사람이 고친 것과 자주 쓰는 단어로 바꾼 것까지다. */
enum class TextVersion { ORIGINAL, EDITED }

/**
 * 내보낼 녹음 하나. DB 의 모양을 모른다. 부르는 쪽이 자기 자료를 여기로 옮겨 담는다.
 *
 * 글, 화자, 줄이 모두 [version] 한 판의 것이다. 두 판을 한 문서에 섞어 담지 않는다.
 *
 * @property utterances 전사하지 않은 녹음이면 비어 있다.
 * @property marks 사람이 남긴 것이라 판이 달라도 같다.
 */
data class ExportDocument(
    val title: String,
    /** 녹음을 시작한 때. 어느 시간대의 시각인지까지 담는다. */
    val startedAt: OffsetDateTime,
    val durationMillis: Long,
    val version: TextVersion,
    val utterances: List<ExportUtterance>,
    val marks: List<ExportMark> = emptyList(),
) {
    /**
     * 발화와 북마크와 메모를 시각 순서로 늘어놓은 것.
     *
     * 같은 시각이면 북마크와 메모가 먼저다. 줄에 남긴 북마크는 그 줄이 시작하는 시각에 있어 가리키는 줄 바로 앞에 온다.
     */
    internal val timeline: List<ExportEntry> get() = (marks + utterances).sortedBy { it.startMillis }
}

sealed interface ExportEntry {
    val startMillis: Long
}

/**
 * 녹음하거나 들으면서 남긴 자리.
 *
 * @property memo 북마크면 null.
 */
data class ExportMark(override val startMillis: Long, val memo: String?) : ExportEntry

data class ExportUtterance(
    override val startMillis: Long,
    val endMillis: Long,
    val speaker: ExportSpeaker,
    /** 사이에 빈칸을 하나씩 두고 이어 붙이면 발화의 글이 된다. */
    val spans: List<ExportSpan>,
    /** 글이 원문과 다르다. */
    val isEdited: Boolean = false,
    /** 모델이 전사하지 못했고 사람이 채우지도 않아 글이 없다. 빠뜨리지 않고 그렇다고 적는다. */
    val isFailed: Boolean = false,
) : ExportEntry {
    val text: String get() = spans.joinToString(" ") { it.text }
}

/** 글의 한 토막. 모델이 낸 단어 하나이거나, 사람이 고친 말 한 덩어리다. */
data class ExportSpan(
    val text: String,
    /** 언제 말했는지 모르면 null. 토막보다 잘게 나누거나 앞뒤로 어림한 시각은 어느 형식에도 적지 않는다. */
    val time: ExportTime?,
    /** 원문과 다른 글이다. */
    val isEdited: Boolean = false,
    /** 이 발화의 화자가 한 말인지 확실하지 않다. */
    val isSpeakerUncertain: Boolean = false,
    /** 둘 이상이 함께 말하는 자리다. */
    val isOverlapped: Boolean = false,
    /** 처음 들을 때 빠져서 다시 들어 되찾은 말이다. 다른 말보다 자주 틀린다. 고쳤으면 false 다. */
    val isRecovered: Boolean = false,
)

data class ExportTime(val startMillis: Long, val endMillis: Long)

sealed interface ExportSpeaker {
    /** 화자를 나누지 않았다. 화자 자리를 아예 쓰지 않는다. */
    data object NotSeparated : ExportSpeaker

    /** 나눠 봤지만 누구인지 정할 근거가 없다. */
    data object Unknown : ExportSpeaker

    /**
     * @property number 녹음 안에서 몇 번째 화자인가. 1 부터.
     * @property isUncertain 가장 그럴듯한 사람일 뿐이다. 모든 형식이 그렇다고 밝혀 적는다.
     */
    data class Person(val number: Int, val name: String?, val isUncertain: Boolean) : ExportSpeaker
}
