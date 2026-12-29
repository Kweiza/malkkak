package app.malgyeol.feature.export

import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.LineWord
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.Transcript
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.export.ExportSpeaker
import app.malgyeol.core.export.ExportWord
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

    private fun exported(vararg lines: TranscriptLine) =
        Transcript(lines.toList(), listOf(kim, second)).toExport(recording, ZoneId.of("Asia/Seoul"))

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

    @Test
    fun `고친 글과 원문을 따로 담고 단어의 표시를 지킨다`() {
        val word = LineWord("내", 1_000, 1_400, isSpeakerUncertain = true, isOverlapped = true)
        val (edited, untouched) = exported(
            line(LineSpeaker.Unknown, text = "네", original = "내", words = listOf(word)), line(LineSpeaker.Unknown),
        ).utterances
        assertThat(edited.originalText).isEqualTo("내")
        assertThat(edited.editedText).isEqualTo("네")
        assertThat(edited.words).containsExactly(ExportWord("내", 1_000, 1_400, isSpeakerUncertain = true, isOverlapped = true))
        assertThat(untouched.editedText).isNull()
    }

    @Test
    fun `전사하지 못한 구간은 사람이 글을 채운 뒤에도 원문이 없다는 것을 안다`() {
        val (lost, filled) = exported(line(LineSpeaker.Unknown, text = ""), line(LineSpeaker.Unknown, "들어 보니 이 말", original = "")).utterances
        assertThat(lost.isFailed).isTrue()
        assertThat(lost.editedText).isNull()
        assertThat(filled.isFailed).isTrue()
        assertThat(filled.editedText).isEqualTo("들어 보니 이 말")
    }

    @Test
    fun `녹음한 때는 기기의 시간대로 적는다`() {
        assertThat(exported().startedAt).isEqualTo(startedAt)
    }

    @Test
    fun `글이 끝까지 있을 때만 내보낸다`() {
        val whole = listOf(ProcessingStatus.Done, ProcessingStatus.Running(RunStage.DIARIZE, 0.2f), ProcessingStatus.Cancelled(RunStage.DIARIZE, 0f))
        val partial = listOf(ProcessingStatus.None, ProcessingStatus.Running(RunStage.TRANSCRIBE, 0.9f), ProcessingStatus.Cancelled(RunStage.TRANSCRIBE, 0.9f))
        assertThat(whole.all { it.hasWholeText }).isTrue()
        assertThat(partial.none { it.hasWholeText }).isTrue()
    }
}
