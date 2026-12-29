package app.malgyeol.core.export

import java.time.format.DateTimeFormatter
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 이름과 뜻을 바꾸면 올린다. 다른 프로그램이 읽는 파일이다. */
private const val FORMAT_VERSION = 1

@OptIn(ExperimentalSerializationApi::class)
private val json = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
    explicitNulls = false
}

internal fun renderJson(document: ExportDocument, options: ExportOptions): String = json.encodeToString(
    JsonDocument(
        formatVersion = FORMAT_VERSION,
        title = document.title,
        startedAt = document.startedAt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
        durationMs = document.durationMillis,
        text = options.version.jsonName,
        utterances = document.utterances.map { it.toJson(options) },
    ),
) + "\n"

private val TextVersion.jsonName: String
    get() = when (this) {
        TextVersion.ORIGINAL -> "original"
        TextVersion.EDITED -> "edited"
    }

private fun ExportUtterance.toJson(options: ExportOptions): JsonUtterance {
    val isEdited = options.version == TextVersion.EDITED && editedText != null
    return JsonUtterance(
        startMs = startMillis.takeIf { options.includeTimestamps },
        endMs = endMillis.takeIf { options.includeTimestamps },
        speaker = speaker.takeIf { options.includeSpeakers }?.toJson(options),
        text = textIn(options.version),
        isEdited = isEdited,
        isFailed = true.takeIf { isFailed },
        // 고친 글 옆에 고치기 전 단어를 두면 어느 쪽이 맞는 글인지 알 수 없다.
        words = words.takeIf { !isEdited && it.isNotEmpty() }?.map { it.toJson(options) },
    )
}

private fun ExportWord.toJson(options: ExportOptions) = JsonWord(
    text = text,
    startMs = startMillis.takeIf { options.includeTimestamps },
    endMs = endMillis.takeIf { options.includeTimestamps },
    speakerUncertain = true.takeIf { options.includeSpeakers && isSpeakerUncertain },
    overlapped = true.takeIf { options.includeSpeakers && isOverlapped },
)

private fun ExportSpeaker.toJson(options: ExportOptions): JsonSpeaker = when (this) {
    ExportSpeaker.NotSeparated -> JsonSpeaker("not_separated")
    ExportSpeaker.Unknown -> JsonSpeaker("unknown")
    is ExportSpeaker.Person -> JsonSpeaker(if (isUncertain) "uncertain" else "known", number, shownName(options))
}

@Serializable
private class JsonDocument(
    @SerialName("format_version") val formatVersion: Int,
    val title: String,
    @SerialName("started_at") val startedAt: String,
    @SerialName("duration_ms") val durationMs: Long,
    /** `original` 이면 모델이 낸 그대로, `edited` 면 고친 글이 있는 곳은 고친 글. */
    val text: String,
    val utterances: List<JsonUtterance>,
)

@Serializable
private class JsonUtterance(
    @SerialName("start_ms") val startMs: Long?,
    @SerialName("end_ms") val endMs: Long?,
    val speaker: JsonSpeaker?,
    val text: String,
    @SerialName("is_edited") val isEdited: Boolean,
    /** 모델이 전사하지 못한 구간. */
    @SerialName("is_failed") val isFailed: Boolean?,
    val words: List<JsonWord>?,
)

/** [status]: `known`, `uncertain`(그럴듯한 사람일 뿐), `unknown`(정할 근거 없음), `not_separated`(나누지 않음). */
@Serializable
private class JsonSpeaker(val status: String, val number: Int? = null, val name: String? = null)

@Serializable
private class JsonWord(
    val text: String,
    @SerialName("start_ms") val startMs: Long?,
    @SerialName("end_ms") val endMs: Long?,
    @SerialName("speaker_uncertain") val speakerUncertain: Boolean?,
    val overlapped: Boolean?,
)
