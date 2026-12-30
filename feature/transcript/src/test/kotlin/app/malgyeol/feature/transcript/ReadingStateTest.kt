package app.malgyeol.feature.transcript

import androidx.compose.runtime.mutableStateOf
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.processing.StartChoice
import app.malgyeol.core.processing.StartRefusal
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import org.junit.Test

/** 읽는 화면이 나눠 가진 상태의 규칙. */
class ReadingStateTest {
    private val matches = List(3) { SearchMatch(row = it, start = 0, end = 2) }

    private fun finding(query: String?, arrival: SearchMatch? = null) = Finding(query, if (query == null) emptyList() else matches, arrival, mutableStateOf(null))

    @Test
    fun `찾아 들어온 자리에서 이어 찾고 끝에서 처음으로 돈다`() {
        val finding = finding("말", arrival = matches[1])
        assertThat(finding.chosenMatch).isEqualTo(matches[1])
        finding.move(1)
        assertThat(finding.chosen).isEqualTo(2)
        finding.move(1)
        assertThat(finding.chosen).isEqualTo(0)
        finding.move(-1)
        assertThat(finding.chosenMatch).isEqualTo(matches[2])
        assertThat(finding.marked).isEqualTo(matches)
    }

    @Test
    fun `찾는 중이 아니면 들어온 자리만 표시한다`() {
        val finding = finding(query = null, arrival = matches[1])
        finding.move(1)
        assertThat(finding.chosenMatch).isEqualTo(matches[1])
        assertThat(finding.marked).containsExactly(matches[1])
        assertThat(finding(query = null).marked).isEmpty()
    }

    @Test
    fun `적힌 만큼만 비워도 모자라지 않게 올려 적는다`() {
        for ((short, told) in listOf(1L to 10_000_000L, 10_000_000L to 10_000_000L, 10_000_001L to 20_000_000L, 1_234_000_000L to 1_240_000_000L)) {
            assertThat(StartRefusal(EngineFailure.STORAGE_FULL, short).bytesToFree).isEqualTo(told)
        }
    }

    private fun setup(status: ProcessingStatus, hasSpeakerModel: Boolean = true, wantsSpeakers: Boolean = true, canTranscribe: Boolean = true) =
        ProcessingSetup(status, canTranscribe, hasModel = true, hasSpeakerModel, wantsSpeakers, TranscriptStyle.VERBATIM, wordCount = 0)

    @Test
    fun `돌고 있거나 저절로 이어질 동안에는 고치지도 다시 하지도 못한다`() {
        val stage = RunStage.DIARIZE
        val working = listOf(
            ProcessingStatus.Queued(stage, 0f), ProcessingStatus.Running(stage, 0.5f), ProcessingStatus.Paused(stage, 0.5f, PauseReason.CHARGER),
            ProcessingStatus.Paused(stage, 0f, PauseReason.MODEL),
        )
        val stopped = listOf(
            ProcessingStatus.Paused(stage, 0.5f, PauseReason.TIME_LIMIT), ProcessingStatus.Cancelled(stage, 0.5f), ProcessingStatus.Done(),
        )
        assertThat(working.filterNot { setup(it).isWorking }).isEmpty()
        assertThat(working.filter { setup(it).canRestart }).isEmpty()
        assertThat(stopped.filter { setup(it).isWorking }).isEmpty()
        assertThat(stopped.filterNot { setup(it).canRestart }).isEmpty()
        assertThat(setup(ProcessingStatus.None).run { isWorking || canRestart }).isFalse()
    }

    @Test
    fun `전사를 못 하는 휴대폰에서는 다시 전사하게 하지 않는다`() {
        assertThat(setup(ProcessingStatus.Done(), canTranscribe = false).canRestart).isFalse()
        assertThat(setup(ProcessingStatus.Cancelled(RunStage.TRANSCRIBE, 0.5f), canTranscribe = false).canRestart).isFalse()
    }

    @Test
    fun `시스템이 앱을 껐다 켜도 열어 둔 창이 그대로다`() {
        val open = listOf(
            Overlay.Line(1), Overlay.Word(2), Overlay.Words("줄"), Overlay.Speakers, Overlay.PickSpeaker(setOf(1L, 2L)), Overlay.SplitHelp,
            Overlay.DeleteMemo(3), Overlay.Restart, Overlay.NoSpeakerModel(StartChoice(TranscriptStyle.CLEAN, usesWords = true)),
        )
        val bytes = ByteArrayOutputStream().also { out -> ObjectOutputStream(out).use { it.writeObject(ArrayList(open)) } }.toByteArray()
        assertThat(ObjectInputStream(bytes.inputStream()).use { it.readObject() }).isEqualTo(open)
    }

    @Test
    fun `화자를 나누기로 했는데 모델이 없을 때만 먼저 묻는다`() {
        assertThat(setup(ProcessingStatus.None, hasSpeakerModel = false).isMissingSpeakerModel).isTrue()
        assertThat(setup(ProcessingStatus.None).isMissingSpeakerModel).isFalse()
        assertThat(setup(ProcessingStatus.None, hasSpeakerModel = false, wantsSpeakers = false).isMissingSpeakerModel).isFalse()
    }
}
