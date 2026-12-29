package app.malgyeol.feature.export

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.ui.NoticeDialog
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
internal class ExportNoticeViewModel @Inject constructor(val saver: ExportSaver) : ViewModel()

/** 저장한 결과를 어느 화면에 있든 한 번 알린다. */
@Composable
fun ExportNoticeHost() {
    val saver = hiltViewModel<ExportNoticeViewModel>().saver
    val state by saver.state.collectAsStateWithLifecycle()
    when (val shown = state) {
        SaveState.Idle, SaveState.Working -> Unit
        SaveState.Saved -> NoticeDialog(
            stringResource(R.string.export_saved_title), stringResource(R.string.export_saved_body), saver::acknowledge,
        )
        SaveState.Failed -> NoticeDialog(
            stringResource(R.string.export_failed_title), stringResource(R.string.export_failed_body), saver::acknowledge,
        )
        is SaveState.Interrupted -> NoticeDialog(
            stringResource(R.string.export_interrupted_title), stringResource(R.string.export_interrupted_body, shown.name), saver::acknowledge,
        )
    }
}
