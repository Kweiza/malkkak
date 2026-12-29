package app.malgyeol.feature.export

import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.TranscriptRepository
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.LineWord
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.Transcript
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.export.ExportDocument
import app.malgyeol.core.export.ExportSpeaker
import app.malgyeol.core.export.ExportUtterance
import app.malgyeol.core.export.ExportWord
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** DB 의 전사 결과를 내보낼 꼴로 옮긴다. */
internal class StoredTranscripts @Inject constructor(
    private val recordings: RecordingRepository,
    private val processing: ProcessingRepository,
    private val transcripts: TranscriptRepository,
) : TranscriptsForExport {
    override fun observe(recordingId: String): Flow<ExportDocument?> = combine(
        recordings.observeDetail(recordingId),
        processing.observeStatus(recordingId),
        transcripts.observe(recordingId),
    ) { detail, status, transcript ->
        // 앞부분만 받아 적은 글을 녹음 전체의 글처럼 내보내지 않는다.
        detail?.recording?.takeIf { status.hasWholeText }?.let { transcript.toExport(it, ZoneId.systemDefault()) }
    }
}

/** 화자를 다 나누지 못했어도 글은 끝까지 있다. */
internal val ProcessingStatus.hasWholeText: Boolean
    get() = this == ProcessingStatus.Done || this is ProcessingStatus.Unfinished && stage == RunStage.DIARIZE

internal fun Transcript.toExport(recording: Recording, zone: ZoneId) = ExportDocument(
    title = recording.title,
    startedAt = Instant.ofEpochMilli(recording.createdAt).atZone(zone).toOffsetDateTime(),
    durationMillis = recording.durationMillis,
    utterances = lines.map(TranscriptLine::toExport),
)

private fun TranscriptLine.toExport() = ExportUtterance(
    startMillis = startMillis,
    endMillis = endMillis,
    speaker = when (val speaker = speaker) {
        LineSpeaker.Pending -> ExportSpeaker.NotSeparated
        LineSpeaker.Unknown -> ExportSpeaker.Unknown
        is LineSpeaker.Likely -> speaker.speaker.toExport(isUncertain = true)
        is LineSpeaker.Known -> speaker.speaker.toExport(isUncertain = false)
    },
    originalText = originalText,
    editedText = text.takeIf { it != originalText },
    words = words.map(LineWord::toExport),
    isFailed = originalText.isEmpty(),
)

private fun Speaker.toExport(isUncertain: Boolean) = ExportSpeaker.Person(number, name, isUncertain)

private fun LineWord.toExport() = ExportWord(text, startMillis, endMillis, isSpeakerUncertain, isOverlapped)
