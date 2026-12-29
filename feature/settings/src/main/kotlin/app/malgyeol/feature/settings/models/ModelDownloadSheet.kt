package app.malgyeol.feature.settings.models

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.common.ROOM_FOR_RECORDING_BYTES
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.core.ui.BottomSheet
import app.malgyeol.core.ui.SheetPadding
import app.malgyeol.core.ui.afterSheet
import app.malgyeol.core.ui.sizeText
import app.malgyeol.core.ui.tabular
import app.malgyeol.feature.settings.R

/** 어느 화면에 있든 모델을 받자는 안내를 여기서만 띄운다. */
@Composable
fun ModelDownloadHost(viewModel: ModelDownloadViewModel) {
    val offer by viewModel.offer.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.lookAgain()
        onPauseOrDispose {}
    }
    offer?.let { ModelDownloadSheet(it, viewModel::download, viewModel::close) }
}

/**
 * 무엇을 얼마나 받는지 보이고 어느 연결로 받을지 고르게 한다.
 *
 * 고른 뒤에도 닫지 않고 그 자리에서 진행률을 보인다. 바로 시작했는지, Wi-Fi 를 기다리는지 알 수 있고 다른 연결로 바꿀 수도 있다.
 */
@Composable
private fun ModelDownloadSheet(offer: DownloadOffer, onDownload: (wifiOnly: Boolean) -> Unit, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    BottomSheet(stringResource(offer.title()), onClose) {
        Column(Modifier.padding(horizontal = SheetPadding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                stringResource(offer.body()),
                // 고르고 나면 제목과 이 글이 바뀐다. 화면을 보지 않는 사람에게도 시작했는지, 기다리는지 알린다.
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
            )
            offer.models.forEach { OfferedModel(it, offer.reach) }
            HorizontalDivider(color = colors.outlineVariant)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!offer.isUnderWay && offer.models.size > 1) SizeLine(stringResource(R.string.models_offer_total), offer.remainingBytes)
                SizeLine(stringResource(R.string.models_offer_free), offer.freeBytes)
            }
            if (offer.shortBytes > 0) {
                val resources = LocalResources.current
                Text(
                    stringResource(
                        R.string.models_offer_short, resources.sizeText(ROOM_FOR_RECORDING_BYTES), resources.sizeText(offer.shortBytes),
                    ),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = colors.error, style = MaterialTheme.typography.bodyMedium,
                )
            }
            Choices(offer, onDownload, onClose)
        }
    }
}

@StringRes
private fun DownloadOffer.title(): Int = when {
    isHeldUp -> R.string.models_offer_title_held_up
    isUnderWay -> R.string.models_offer_title_busy
    models.all(ModelStatus::hasUpdate) -> R.string.models_offer_title_update
    models.any { it.isMissing && it.spec.id.task == ModelTask.TRANSCRIPTION } -> R.string.models_offer_title_transcription
    else -> R.string.models_offer_title_diarization
}

@StringRes
private fun DownloadOffer.body(): Int = when {
    isHeldUp -> R.string.models_offer_body_held_up
    isUnderWay -> R.string.models_offer_body_busy
    else -> R.string.models_offer_body
}

private val DownloadOffer.isHeldUp: Boolean get() = models.all { it.isHeldUp(reach) }

/** 하는 일과 받을 크기. 받다 만 것이 있으면 어디까지 받았는지도 보인다. */
@Composable
private fun OfferedModel(status: ModelStatus, reach: Reach) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SizeLine(stringResource(status.spec.id.task.title), status.remainingBytes.takeUnless { status.isInProgress })
        ModelProgress(status, reach)
    }
}

/** 이름은 왼쪽에, 크기는 오른쪽 끝에. 화면 읽기는 한 번에 읽는다. */
@Composable
private fun SizeLine(name: String, bytes: Long?) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (bytes != null) Text(LocalResources.current.sizeText(bytes), style = MaterialTheme.typography.titleMedium.tabular)
    }
}

@Composable
private fun Choices(offer: DownloadOffer, onDownload: (wifiOnly: Boolean) -> Unit, onClose: () -> Unit) {
    val size = LocalResources.current.sizeText(offer.remainingBytes)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (offer.hasChoice) {
            val wifiHint = when (offer.reach) {
                Reach.WIFI -> R.string.models_offer_wifi_ready
                Reach.METERED_WIFI -> R.string.models_offer_wifi_metered
                Reach.MOBILE, Reach.NONE -> R.string.models_offer_wifi_wait
            }
            // 고른 뒤에도 두 단추를 제자리에 둔다. 하나를 치우면 다른 단추가 그 자리로 와서, 두 번 누른 손이 그것을 누른다.
            Choice(offer, wifiOnly = true, stringResource(R.string.models_offer_wifi), stringResource(wifiHint), onDownload)
            Choice(
                offer, wifiOnly = false,
                stringResource(R.string.models_offer_mobile), stringResource(R.string.models_offer_mobile_body, size), onDownload,
            )
        }
        TextButton(afterSheet(act = onClose), Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(if (offer.isUnderWay) R.string.models_offer_close else R.string.models_offer_later))
        }
    }
}

@Composable
private fun Choice(offer: DownloadOffer, wifiOnly: Boolean, title: String, hint: String, onDownload: (wifiOnly: Boolean) -> Unit) {
    val description = if (offer.isWifiOnly == wifiOnly) stringResource(R.string.models_offer_chosen) else hint
    ChoiceButton(title, description, isMain = wifiOnly, isEnabled = offer.canChoose(wifiOnly)) { onDownload(wifiOnly) }
}

/** 누르면 어떻게 되는지까지 적힌 넓은 단추. */
@Composable
private fun ChoiceButton(title: String, description: String, isMain: Boolean, isEnabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick, Modifier.fillMaxWidth().heightIn(min = 64.dp), isEnabled,
        colors = if (isMain) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
            Text(description, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
        }
    }
}
