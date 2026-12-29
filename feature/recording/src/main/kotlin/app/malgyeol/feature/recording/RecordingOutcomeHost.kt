package app.malgyeol.feature.recording

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.audio.capture.StopReason
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.RecorderState
import app.malgyeol.core.audio.recorder.RecorderState.Outcome
import app.malgyeol.core.audio.recorder.StartFailure
import app.malgyeol.core.database.Trash
import app.malgyeol.core.database.model.TrashedRecording
import app.malgyeol.core.database.model.totalBytes
import app.malgyeol.core.ui.AppDialog
import app.malgyeol.core.ui.DialogAction
import app.malgyeol.core.ui.DialogText
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.core.ui.sizeText
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import app.malgyeol.core.ui.R as UiR

@HiltViewModel
class RecordingOutcomeViewModel @Inject constructor(val recorder: Recorder, trash: Trash) : ViewModel() {
    val trashed: StateFlow<List<TrashedRecording>> =
        trash.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}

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
    onOpenTrash: () -> Unit,
    viewModel: RecordingOutcomeViewModel = hiltViewModel(),
) {
    val state by viewModel.recorder.state.collectAsStateWithLifecycle()
    val outcome = (state as? RecorderState.Idle)?.outcome ?: return
    val settle = {
        viewModel.recorder.acknowledge()
        onSettled((outcome as? Outcome.Saved)?.recordingId)
    }
    val tellStorageFull = @Composable { title: Int, message: Int ->
        val trashed by viewModel.trashed.collectAsStateWithLifecycle()
        StorageFullDialog(stringResource(title), stringResource(message), trashed, settle) { settle(); onOpenTrash() }
    }
    when (outcome) {
        is Outcome.Saved -> {
            val message = outcome.reason.message()
            when {
                message == null -> LaunchedEffect(outcome) { settle() }
                outcome.reason == StopReason.STORAGE_FULL -> tellStorageFull(R.string.recording_ended_title, message)
                else -> NoticeDialog(stringResource(R.string.recording_ended_title), stringResource(message), settle)
            }
        }
        Outcome.Empty -> NoticeDialog(
            stringResource(R.string.recording_empty_title), stringResource(R.string.recording_empty_body), settle,
        )
        is Outcome.NotStarted -> {
            val message = outcome.failure.message()
            if (outcome.failure == StartFailure.STORAGE_FULL) tellStorageFull(R.string.recording_failed_title, message)
            else NoticeDialog(stringResource(R.string.recording_failed_title), stringResource(message), settle)
        }
    }
}

/** 휴지통에 든 것이 있으면 거기부터 비우기를 권한다. 저절로 지우지는 않는다. */
@Composable
private fun StorageFullDialog(title: String, body: String, trashed: List<TrashedRecording>, onClose: () -> Unit, onOpenTrash: () -> Unit) {
    val ok = DialogAction(stringResource(UiR.string.ui_ok), onClick = onClose)
    val open = DialogAction(stringResource(R.string.recording_trash_open), onClick = onOpenTrash).takeIf { trashed.isNotEmpty() }
    AppDialog(title, onClose, confirm = open ?: ok, dismiss = ok.takeIf { open != null }) {
        DialogText(body)
        if (open == null) return@AppDialog
        Spacer(Modifier.height(8.dp))
        DialogText(stringResource(R.string.recording_trash_hint, trashed.size, LocalResources.current.sizeText(trashed.totalBytes)))
    }
}
