package app.malgyeol.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.importer.Importer
import app.malgyeol.core.ui.NoticeDialog
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class ImportNoticeViewModel @Inject constructor(val importer: Importer) : ViewModel()

/**
 * 어느 화면에 있든 알아야 하는 가져오기 소식을 앱 전체에서 한 번만 처리한다.
 *
 * @param onArrived 다른 앱이 공유한 파일이 들어왔다. 진행 상황은 홈에 있다.
 */
@Composable
fun ImportNoticeHost(onArrived: () -> Unit, viewModel: ImportNoticeViewModel = hiltViewModel()) {
    val importer = viewModel.importer
    val hasArrived by importer.hasArrived.collectAsStateWithLifecycle()
    val interrupted by importer.queue.interrupted.collectAsStateWithLifecycle()

    if (hasArrived) {
        LaunchedEffect(Unit) {
            onArrived()
            importer.acknowledgeArrival()
        }
    }
    val first = interrupted.firstOrNull() ?: return
    NoticeDialog(
        title = stringResource(R.string.home_import_interrupted_title),
        body = if (interrupted.size == 1) {
            stringResource(R.string.home_import_interrupted_body, first)
        } else {
            pluralStringResource(R.plurals.home_import_interrupted_body_many, interrupted.size - 1, first, interrupted.size - 1)
        },
        onClose = importer.queue::acknowledgeInterrupted,
    )
}
