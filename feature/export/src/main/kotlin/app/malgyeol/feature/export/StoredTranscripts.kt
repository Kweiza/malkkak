package app.malgyeol.feature.export

import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.TranscriptRepository
import app.malgyeol.core.database.model.LineSpan
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RecordingDetail
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.Transcript
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.database.model.spans
import app.malgyeol.core.export.ExportDocument
import app.malgyeol.core.export.ExportMark
import app.malgyeol.core.export.ExportSpan
import app.malgyeol.core.export.ExportSpeaker
import app.malgyeol.core.export.ExportTime
import app.malgyeol.core.export.ExportUtterance
import app.malgyeol.core.export.TextVersion
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn

/** DB 의 전사 결과와 북마크, 메모를 내보낼 꼴로 옮긴다. */
internal class StoredTranscripts @Inject constructor(
    private val recordings: RecordingRepository,
    private val processing: ProcessingRepository,
    private val transcripts: TranscriptRepository,
) : TranscriptsForExport {
    override fun observe(recordingId: String): Flow<ExportVersions?> = combine(
        recordings.observeDetail(recordingId),
        processing.observeStatus(recordingId),
        transcripts.observe(recordingId, TranscriptVersion.ORIGINAL),
        transcripts.observe(recordingId, TranscriptVersion.CORRECTED),
    ) { detail, status, original, corrected ->
        detail?.toExport(original, corrected, status, ZoneId.systemDefault())
    }.flowOn(Dispatchers.Default)
}

/** 화자를 다 나누지 못했어도 글은 끝까지 있다. */
internal val ProcessingStatus.hasWholeText: Boolean
    get() = this is ProcessingStatus.Done || this is ProcessingStatus.Unfinished && stage == RunStage.DIARIZE

internal fun RecordingDetail.toExport(original: Transcript, corrected: Transcript, status: ProcessingStatus, zone: ZoneId): ExportVersions {
    val marks = markers.map { ExportMark(it.positionMillis, it.text) }
    fun export(transcript: Transcript, version: TextVersion) = ExportDocument(
        title = recording.title,
        startedAt = Instant.ofEpochMilli(recording.createdAt).atZone(zone).toOffsetDateTime(),
        durationMillis = recording.durationMillis,
        version = version,
        // 앞부분만 받아 적은 글을 녹음 전체의 글처럼 내보내지 않는다.
        utterances = if (status.hasWholeText) transcript.toExport() else emptyList(),
        marks = marks,
    )
    return ExportVersions(export(original, TextVersion.ORIGINAL), export(corrected, TextVersion.EDITED))
}

/** 사람이 지운 줄은 싣지 않는다. 원문에는 지운 줄이 없으므로 그대로 다 실린다. */
private fun Transcript.toExport(): List<ExportUtterance> = lines.filterNot { it.isRemoved }.map(TranscriptLine::toExport)

private fun TranscriptLine.toExport() = ExportUtterance(
    startMillis = startMillis,
    endMillis = endMillis,
    speaker = when (val speaker = speaker) {
        LineSpeaker.Pending -> ExportSpeaker.NotSeparated
        LineSpeaker.Unknown -> ExportSpeaker.Unknown
        is LineSpeaker.Likely -> speaker.speaker.toExport(isUncertain = true)
        is LineSpeaker.Known -> speaker.speaker.toExport(isUncertain = false)
    },
    spans = spans().map(LineSpan::toExport),
    isEdited = isTextEdited,
    isFailed = isFailed,
)

private fun Speaker.toExport(isUncertain: Boolean) = ExportSpeaker.Person(number, name, isUncertain)

private fun LineSpan.toExport() =
    ExportSpan(text, time?.let { ExportTime(it.startMillis, it.endMillis) }, isEdited, isSpeakerUncertain, isOverlapped, isRecovered)
