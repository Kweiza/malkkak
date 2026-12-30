package app.malgyeol.feature.export

import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.LineWord
import app.malgyeol.core.database.model.Marker
import app.malgyeol.core.database.model.MarkerKind
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingDetail
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.Transcript
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.export.ExportMark
import app.malgyeol.core.export.ExportSpan
import app.malgyeol.core.export.ExportSpeaker
import app.malgyeol.core.export.ExportTime
import com.google.common.truth.Truth.assertThat
import java.time.OffsetDateTime
import java.time.ZoneId
import org.junit.Test

class StoredTranscriptsTest {
    private val startedAt = OffsetDateTime.parse("2026-12-29T15:04:05+09:00")
    private val recording = Recording(
        id = "a", title = "회의", createdAt = startedAt.toInstant().toEpochMilli(), durationMillis = 60_000, sizeBytes = 1,
        state = RecordingState.SAVED, isRecovered = false, isFavorite = false, folderId = null,
        sampleRateHz = 48_000, channels = 1, inputName = null,
    )
    private val kim = Speaker(id = 7, number = 1, name = "김 팀장")
    private val second = Speaker(id = 9, number = 2, name = null)

    private val markers = listOf(Marker(1, 3_000, MarkerKind.BOOKMARK, null), Marker(2, 4_000, MarkerKind.MEMO, "예산 확인"))

    private fun versions(original: List<TranscriptLine>, corrected: List<TranscriptLine> = original, status: ProcessingStatus = ProcessingStatus.Done()) =
        RecordingDetail(recording, markers, gaps = emptyList())
            .toExport(Transcript(original, listOf(kim, second)), Transcript(corrected, listOf(kim, second)), status, ZoneId.of("Asia/Seoul"))

    private fun exported(vararg lines: TranscriptLine) = versions(lines.toList()).edited

    private fun line(speaker: LineSpeaker, text: String = "네", original: String = text, words: List<LineWord> = emptyList()) =
        TranscriptLine(1, 1_000, 2_000, speaker, text, words, isFailed = text.isEmpty(), originalText = original)

    @Test
    fun `확정, 그럴듯함, 모름, 나누기 전을 서로 다른 것으로 옮긴다`() {
        val speakers = exported(
            line(LineSpeaker.Known(kim)), line(LineSpeaker.Likely(second)), line(LineSpeaker.Unknown), line(LineSpeaker.Pending),
        ).utterances.map { it.speaker }
        assertThat(speakers).containsExactly(
            ExportSpeaker.Person(1, "김 팀장", isUncertain = false),
            ExportSpeaker.Person(2, null, isUncertain = true),
            ExportSpeaker.Unknown,
            ExportSpeaker.NotSeparated,
        ).inOrder()
    }

    private fun word(text: String, start: Long, isUncertain: Boolean = false, isRecovered: Boolean = false) =
        LineWord(text, start, start + 400, isSpeakerUncertain = isUncertain, isOverlapped = false, isRecovered = isRecovered)

    @Test
    fun `고친 말은 화면과 같은 토막으로 옮기고 끼워 넣은 말에는 시각이 없다`() {
        val words = listOf(word("가", 1_000), word("나", 1_400, isUncertain = true, isRecovered = true), word("다", 1_800, isRecovered = true))
        val utterance = exported(line(LineSpeaker.Unknown, text = "가 새 말 다 끝", original = "가 나 다", words = words)).utterances.single()
        assertThat(utterance.isEdited).isTrue()
        assertThat(utterance.text).isEqualTo("가 새 말 다 끝")
        assertThat(utterance.spans).containsExactly(
            ExportSpan("가", ExportTime(1_000, 1_400)),
            ExportSpan("새 말", ExportTime(1_400, 1_800), isEdited = true, isSpeakerUncertain = true),
            ExportSpan("다", ExportTime(1_800, 2_200), isRecovered = true),
            ExportSpan("끝", time = null, isEdited = true),
        ).inOrder()
    }

    @Test
    fun `지운 줄은 싣지 않고 전사하지 못한 구간은 싣는다`() {
        val kept = exported(
            line(LineSpeaker.Unknown, text = "", original = "지운 말").copy(isFailed = false),
            line(LineSpeaker.Unknown, text = ""),
            line(LineSpeaker.Unknown, "들어 보니 이 말", original = ""),
        ).utterances
        assertThat(kept.map { it.text to it.isFailed }).containsExactly("" to true, "들어 보니 이 말" to false).inOrder()
    }

    @Test
    fun `글을 고치지 않고 화자나 줄만 바꿔도 두 판이 다르다`() {
        val original = listOf(line(LineSpeaker.Likely(second)))
        assertThat(versions(original).differ).isFalse()
        assertThat(versions(original, listOf(line(LineSpeaker.Known(kim)))).differ).isTrue()
        assertThat(versions(original, original + original).differ).isTrue()
    }

    @Test
    fun `북마크와 메모는 두 판 모두에, 글이 끝까지 있지 않아도 싣는다`() {
        val marks = listOf(ExportMark(3_000, memo = null), ExportMark(4_000, "예산 확인"))
        val lines = listOf(line(LineSpeaker.Known(kim)))
        val whole = versions(lines)
        assertThat(listOf(whole.original.marks, whole.edited.marks)).containsExactly(marks, marks)
        assertThat(whole.edited.utterances).hasSize(1)

        val partial = versions(lines, status = ProcessingStatus.Running(RunStage.TRANSCRIBE, 0.9f))
        assertThat(partial.original.utterances + partial.edited.utterances).isEmpty()
        assertThat(partial.edited.marks).isEqualTo(marks)
    }

    @Test
    fun `녹음한 때는 기기의 시간대로 적는다`() {
        assertThat(exported().startedAt).isEqualTo(startedAt)
    }

    @Test
    fun `글이 끝까지 있을 때만 내보낸다`() {
        val whole = listOf(ProcessingStatus.Done(), ProcessingStatus.Done(isMissingSpeakers = true), ProcessingStatus.Running(RunStage.DIARIZE, 0.2f), ProcessingStatus.Cancelled(RunStage.DIARIZE, 0f))
        val partial = listOf(ProcessingStatus.None, ProcessingStatus.Running(RunStage.TRANSCRIBE, 0.9f), ProcessingStatus.Cancelled(RunStage.TRANSCRIBE, 0.9f))
        assertThat(whole.all { it.hasWholeText }).isTrue()
        assertThat(partial.none { it.hasWholeText }).isTrue()
    }
}
