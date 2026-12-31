package app.malgyeol.feature.home

import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.processing.title
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RowStatusTest {
    @Test
    fun `모델이 없어도 이미 전사한 녹음은 전사됨이다`() {
        assertThat(status(ProcessingStatus.Done(), hasModel = false)).isEqualTo(RowStatus(R.string.home_status_done, StatusTone.DONE))
        assertThat(status(null, hasModel = false)).isEqualTo(RowStatus(R.string.home_status_model_missing))
        assertThat(status(null, hasModel = true)).isEqualTo(RowStatus(R.string.home_status_waiting))
    }

    /** 모델이 없다고 하면 받아야 하는 줄 안다. 앞선 판에서 기다리게 해 둔 것도 이 휴대폰에서는 끝나지 않는다. */
    @Test
    fun `녹음만 되는 휴대폰에서는 전사를 두고 아무 말도 하지 않는다`() {
        fun status(processing: ProcessingStatus?) =
            rowStatus(recording(RecordingState.SAVED), isActive = false, processing, hasModel = false, canTranscribe = false)
        val waiting = ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0f, PauseReason.MODEL)
        val stopped = ProcessingStatus.Cancelled(RunStage.TRANSCRIBE, 0f)
        val failed = ProcessingStatus.Failed(RunStage.TRANSCRIBE, 0f, EngineFailure.DEVICE_UNAVAILABLE)
        for (processing in listOf(null, ProcessingStatus.None, waiting, stopped, failed)) {
            assertThat(status(processing)).isEqualTo(RowStatus(label = null))
        }
        assertThat(status(ProcessingStatus.Done())).isEqualTo(RowStatus(R.string.home_status_done, StatusTone.DONE))
        assertThat(rowStatus(recording(RecordingState.RECORDING), isActive = true, null, hasModel = false, canTranscribe = false).label)
            .isEqualTo(R.string.home_status_recording)
    }

    @Test
    fun `진행률은 그 단계 안에서의 것이고 올림하지 않는다`() {
        val transcribing = ProcessingStatus.Running(RunStage.TRANSCRIBE, 0.999f)
        assertThat(status(transcribing)).isEqualTo(RowStatus(transcribing.title(), StatusTone.BUSY, 99))
        val diarizing = ProcessingStatus.Running(RunStage.DIARIZE, 0f)
        assertThat(status(diarizing)).isEqualTo(RowStatus(diarizing.title(), StatusTone.BUSY, 0))
    }

    @Test
    fun `손이 가야 하는 것만 도드라진다`() {
        val failed = ProcessingStatus.Failed(RunStage.DIARIZE, 0.5f, EngineFailure.INTERNAL)
        assertThat(status(failed)).isEqualTo(RowStatus(failed.title(), StatusTone.FAILED))
        val paused = ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0.5f, PauseReason.HEAT)
        assertThat(status(paused)).isEqualTo(RowStatus(paused.title()))
        val interrupted = paused.copy(reason = PauseReason.INTERRUPTED)
        assertThat(status(interrupted)).isEqualTo(RowStatus(interrupted.title(), StatusTone.FAILED))
        assertThat(interrupted.title()).isNotEqualTo(paused.title())
        // 저절로 할 것이다. 모델이 없다고만 하면 직접 시켜야 하는 줄 안다.
        val waiting = paused.copy(reason = PauseReason.MODEL)
        assertThat(status(waiting, hasModel = false)).isEqualTo(RowStatus(waiting.title()))
    }

    @Test
    fun `녹음 중이면 처리 상태보다 녹음이 먼저다`() {
        assertThat(rowStatus(recording(RecordingState.RECORDING), isActive = true, null, hasModel = true, canTranscribe = true))
            .isEqualTo(RowStatus(R.string.home_status_recording, StatusTone.RECORDING))
        assertThat(rowStatus(recording(RecordingState.RECORDING), isActive = false, null, hasModel = true, canTranscribe = true))
            .isEqualTo(RowStatus(R.string.home_status_unfinished, StatusTone.FAILED))
    }

    @Test
    fun `소리 없이 메모만 남은 녹음은 전사를 기다린다고 하지 않는다`() {
        val silent = recording(RecordingState.SAVED).copy(durationMillis = 0)
        for (hasModel in listOf(true, false)) {
            assertThat(rowStatus(silent, isActive = false, processing = null, hasModel, canTranscribe = true)).isEqualTo(RowStatus(R.string.home_status_no_sound))
        }
    }

    private fun status(processing: ProcessingStatus?, hasModel: Boolean = true) =
        rowStatus(recording(RecordingState.SAVED), isActive = false, processing, hasModel, canTranscribe = true)

    private fun recording(state: RecordingState) = Recording(
        id = "a", title = "회의", createdAt = 0, durationMillis = 1_000, sizeBytes = 1, state = state,
        isRecovered = false, isFavorite = false, folderId = null, sampleRateHz = 48_000, channels = 1, inputName = null,
    )
}
