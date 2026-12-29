package app.malgyeol.feature.recording

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.core.ui.durationText
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class RecoveryNoticeViewModel @Inject constructor(val recovery: RecordingRecovery) : ViewModel()

/** 되살린 녹음이 있으면 한 번 알린다. */
@Composable
fun RecoveryNoticeHost(viewModel: RecoveryNoticeViewModel = hiltViewModel()) {
    val report by viewModel.recovery.report.collectAsStateWithLifecycle()
    report?.let {
        NoticeDialog(
            title = stringResource(R.string.recording_recovered_title),
            body = pluralStringResource(
                R.plurals.recording_recovered_body, it.count, it.count, durationText(it.totalMillis),
            ),
            onClose = viewModel.recovery::acknowledge,
        )
    }
}
