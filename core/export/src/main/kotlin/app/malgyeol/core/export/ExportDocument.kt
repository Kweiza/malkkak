package app.malgyeol.core.export

import java.time.OffsetDateTime

/** 내보낼 녹음 하나. DB 의 모양을 모른다. 부르는 쪽이 자기 자료를 여기로 옮겨 담는다. */
data class ExportDocument(
    val title: String,
    /** 녹음을 시작한 때. 어느 시간대의 시각인지까지 담는다. */
    val startedAt: OffsetDateTime,
    val durationMillis: Long,
    val utterances: List<ExportUtterance>,
)

data class ExportUtterance(
    val startMillis: Long,
    val endMillis: Long,
    val speaker: ExportSpeaker,
    /** 모델이 낸 그대로의 글. */
    val originalText: String,
    /** 고친 글. 고친 적이 없으면 null. */
    val editedText: String? = null,
    /** 원문의 단어. 시각을 맞추지 못한 발화면 비어 있다. */
    val words: List<ExportWord> = emptyList(),
    /** 모델이 전사하지 못한 구간이라 원문이 비어 있다. 빠뜨리지 않고 그렇다고 적는다. */
    val isFailed: Boolean = false,
)

data class ExportWord(
    val text: String,
    val startMillis: Long,
    val endMillis: Long,
    /** 이 발화의 화자가 한 말인지 확실하지 않다. */
    val isSpeakerUncertain: Boolean = false,
    /** 둘 이상이 함께 말하는 자리다. */
    val isOverlapped: Boolean = false,
)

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
