package app.malgyeol.feature.settings.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.feature.settings.R

/** 받고 있거나 받다 멈춘 모델. 홈의 목록 위에 놓인다. 없으면 아무것도 그리지 않는다. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelProgressPanel(viewModel: ModelDownloadViewModel, modifier: Modifier = Modifier) {
    val models by viewModel.unfinished.collectAsStateWithLifecycle()
    val reach by viewModel.reach.collectAsStateWithLifecycle()
    if (models.isEmpty()) return
    val inProgress = models.filter(ModelStatus::isInProgress)
    Panel(modifier) {
        Column(
            Modifier.padding(start = PanelPadding, end = PanelPadding, top = 16.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(
                    when {
                        inProgress.isEmpty() -> R.string.models_home_stopped
                        inProgress.all { it.isHeldUp(reach) } -> R.string.models_home_held_up
                        else -> R.string.models_home_receiving
                    },
                ),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            models.forEach {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(it.spec.id.task.title), style = MaterialTheme.typography.titleMedium)
                    ModelProgress(it, reach)
                }
            }
            FlowRow(Modifier.offset(x = TextButtonStart), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (inProgress.isEmpty()) {
                    TextButton(viewModel::askUnfinished) { Text(stringResource(R.string.models_resume)) }
                } else {
                    // 다 받아 확인하는 중에는 바꿀 것이 없다.
                    if (inProgress.any { it.remainingBytes > 0 }) {
                        TextButton({ viewModel.ask(inProgress.ids()) }) { Text(stringResource(R.string.models_change_network)) }
                    }
                    TextButton(viewModel::pause) { Text(stringResource(R.string.models_pause)) }
                }
            }
        }
    }
}
