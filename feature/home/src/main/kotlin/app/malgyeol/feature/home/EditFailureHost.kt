package app.malgyeol.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.ui.NoticeDialog
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class EditFailureViewModel @Inject constructor(val edits: EditRunner) : ViewModel()

/** 어느 화면에서 고쳤든, 적지 못했으면 앱 전체에서 한 번만 알린다. */
@Composable
fun EditFailureHost(viewModel: EditFailureViewModel = hiltViewModel()) {
    val hasFailed by viewModel.edits.hasFailed.collectAsStateWithLifecycle()
    if (hasFailed) {
        NoticeDialog(
            stringResource(R.string.home_edit_failed_title), stringResource(R.string.home_edit_failed_body),
            onClose = viewModel.edits::acknowledgeFailure,
        )
    }
}
