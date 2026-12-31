package app.malgyeol.feature.settings.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.malgyeol.core.modelmanager.InstallActivity
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.ProgressLine
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.sizeText
import app.malgyeol.core.ui.tabular
import app.malgyeol.feature.settings.R

/** 모델 하나: 이름과 상태, 진행률, 멈춘 까닭, 할 수 있는 일. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelRow(status: ModelStatus, reach: Reach?, actions: List<ModelAction>, onAction: (ModelAction) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(start = PanelPadding, end = PanelPadding, top = 16.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TitleAndDescription(stringResource(status.spec.id.title), status.summary())
        if (!status.spec.isUsable) {
            val why = if (status.spec.id.isRetired) R.string.models_unusable else R.string.models_unusable_here
            Text(stringResource(why), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        ModelProgress(status, reach)
        // 아직 쓸 수 없는 모델은 첫 단추가 다음에 할 일이다. 설치된 모델에는 권할 일이 없다.
        val hasMain = status.installed == null || status.hasUpdate
        FlowRow(Modifier.offset(x = if (hasMain) 0.dp else TextButtonStart), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            actions.forEachIndexed { index, action ->
                if (index == 0 && hasMain) {
                    FilledTonalButton({ onAction(action) }) { Text(stringResource(action.label)) }
                } else {
                    TextButton({ onAction(action) }) { Text(stringResource(action.label)) }
                }
            }
        }
    }
}

/** 바탕 없는 단추는 글이 단추 안쪽에서 시작한다. 이만큼 당기면 위의 글과 세로줄이 맞는다. */
internal val TextButtonStart = -ButtonDefaults.TextButtonContentPadding.calculateLeftPadding(LayoutDirection.Ltr)

/** 어디까지 받았는지, 무엇을 기다리는지, 왜 멈췄는지. 하는 일이 없으면 아무것도 그리지 않는다. */
@Composable
internal fun ModelProgress(status: ModelStatus, reach: Reach?) {
    val activity = status.activity ?: return
    val resources = LocalResources.current
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyMedium
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(resources.activityText(activity, status.request, reach), color = colors.onSurfaceVariant, style = style.tabular)
        ProgressLine(activity.doneBytes.toFloat() / activity.totalBytes)
        (activity as? InstallActivity.Stopped)?.problem?.let {
            Text(resources.problemText(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.error, style = style)
        }
    }
}

/** 「설치됨 · 2.35 GB · 버전 c5ee570」 */
@Composable
private fun ModelStatus.summary(): String {
    val size = LocalResources.current.sizeText(installed?.sizeBytes ?: spec.file.size)
    val model = installed ?: return if (activity == null) stringResource(R.string.models_absent, size) else size
    val text = stringResource(R.string.models_installed, size, model.revision.take(REVISION_LENGTH))
    return if (hasUpdate) "$text\n${stringResource(R.string.models_has_update)}" else text
}

internal const val REVISION_LENGTH = 7
