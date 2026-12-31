package app.malgyeol.feature.update

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.ui.LinkRow
import app.malgyeol.core.ui.PanelDivider
import app.malgyeol.core.ui.SwitchRow

/** 설정의 「앱 정보」 묶음에서 버전 아래에 놓는 줄. */
@Composable
fun UpdateRows(viewModel: UpdateViewModel = hiltViewModel()) {
    val choices by viewModel.choices.collectAsStateWithLifecycle()
    val openPage = rememberReleasePage()
    val (isOn, newer, check) = choices ?: return
    PanelDivider()
    SwitchRow(stringResource(R.string.update_auto_title), stringResource(R.string.update_auto_body), isOn, viewModel::setOn)
    PanelDivider()
    val said = when (check) {
        ManualCheck.NOT_ASKED -> R.string.update_check_body
        ManualCheck.ASKING -> R.string.update_check_asking
        ManualCheck.ANSWERED -> if (newer == null) R.string.update_check_latest else R.string.update_check_newer
        ManualCheck.FAILED -> R.string.update_check_failed
    }
    // 누른 줄의 글이 그 자리에서 바뀐다. 화면 읽기에도 들리게 한다.
    LinkRow(
        stringResource(R.string.update_check_title), stringResource(said),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, viewModel::askNow,
    )
    // 누르던 줄이 밀려나지 않게 그 아래에 둔다.
    if (newer != null) {
        PanelDivider()
        LinkRow(stringResource(R.string.update_announced, newer.toString()), stringResource(R.string.update_how), onClick = openPage)
    }
}
