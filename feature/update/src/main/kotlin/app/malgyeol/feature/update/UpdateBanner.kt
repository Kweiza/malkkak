package app.malgyeol.feature.update

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.R as UiR

/** 앱을 켜거나 앞으로 가져올 때마다 물을 때가 되었는지 본다. 앱 전체에 하나만 둔다. */
@Composable
fun UpdateCheckHost(viewModel: UpdateViewModel = hiltViewModel()) {
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.askIfDue() }
}

/** 새 버전이 나왔다는 홈의 소식. 없으면 아무것도 그리지 않는다. */
@Composable
fun UpdateBanner(modifier: Modifier = Modifier, viewModel: UpdateViewModel = hiltViewModel()) {
    val announced by viewModel.announced.collectAsStateWithLifecycle()
    val openPage = rememberReleasePage()
    val version = announced ?: return
    Panel(modifier) {
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.update_open), role = Role.Button, onClick = openPage),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TitleAndDescription(
                stringResource(R.string.update_announced, version.toString()), stringResource(R.string.update_how),
                Modifier.weight(1f).padding(start = PanelPadding, top = 14.dp, bottom = 14.dp),
            )
            IconButton({ viewModel.dismiss(version) }, Modifier.padding(horizontal = 4.dp)) {
                Icon(
                    painterResource(UiR.drawable.ic_close), stringResource(R.string.update_dismiss),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
