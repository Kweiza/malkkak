package app.malgyeol.feature.recording

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.RecorderState
import app.malgyeol.core.audio.recorder.RecorderState.Outcome
import app.malgyeol.core.ui.NoticeDialog
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class RecordingOutcomeViewModel @Inject constructor(val recorder: Recorder) : ViewModel()

/**
 * 녹음이 끝난 뒤의 일을 앱 전체에서 한 번만 처리한다.
 *
 * 녹음은 녹음 화면, 알림, 저장공간 부족 어디서든 끝날 수 있고, 그때 사용자는 어느 화면에나 있을 수 있다.
 *
 * @param onSettled 알릴 것을 다 알린 뒤 불린다. 저장된 녹음이 있으면 그 id.
 */
@Composable
fun RecordingOutcomeHost(
    onSettled: (savedId: String?) -> Unit,
    viewModel: RecordingOutcomeViewModel = hiltViewModel(),
) {
    val state by viewModel.recorder.state.collectAsStateWithLifecycle()
    val outcome = (state as? RecorderState.Idle)?.outcome ?: return
    val settle = {
        viewModel.recorder.acknowledge()
        onSettled((outcome as? Outcome.Saved)?.recordingId)
    }
    when (outcome) {
        is Outcome.Saved -> {
            val message = outcome.reason.message()
            if (message == null) {
                LaunchedEffect(outcome) { settle() }
            } else {
                NoticeDialog(stringResource(R.string.recording_ended_title), stringResource(message), settle)
            }
        }
        Outcome.Empty -> NoticeDialog(
            stringResource(R.string.recording_empty_title), stringResource(R.string.recording_empty_body), settle,
        )
        is Outcome.NotStarted -> NoticeDialog(
            stringResource(R.string.recording_failed_title), stringResource(outcome.failure.message()), settle,
        )
    }
}
