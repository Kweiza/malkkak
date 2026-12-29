package app.malgyeol.feature.settings.advanced

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.malgyeol.core.processing.measure.EngineMeasurement
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.currentLocale
import app.malgyeol.core.ui.dateText
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.timeText
import app.malgyeol.core.ui.toLocalDateTime
import app.malgyeol.feature.settings.R
import app.malgyeol.feature.settings.models.sizeText

/** 이름과 값 한 줄. [value] 가 null 이면 「모름」이라고 적는다. 어림한 값으로 채우지 않는다. */
@Composable
internal fun ValueRow(@StringRes label: Int, value: String?) {
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = PanelPadding, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(label), Modifier.weight(0.42f),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value ?: stringResource(R.string.diag_unknown), Modifier.weight(0.58f), style = MaterialTheme.typography.bodyMedium.tabular)
    }
}

/** 한 번 돌린 것의 측정값. 진단과 벤치마크가 같은 꼴로 보여 준다. */
@Composable
internal fun MeasurementRows(measured: EngineMeasurement) {
    val resources = LocalResources.current
    val locale = currentLocale()
    val finishedAt = measured.finishedAtMillis.toLocalDateTime()
    ValueRow(R.string.diag_finished_at, "${finishedAt.dateText(locale)} ${finishedAt.timeText(locale)}")
    ValueRow(R.string.diag_device, measured.device?.let { "${it.name} · ${measured.deviceName}" })
    ValueRow(
        R.string.diag_share,
        measured.device?.let {
            stringResource(R.string.diag_share_value, measured.acceleratorShare * 100, (1 - measured.acceleratorShare) * 100)
        },
    )
    // 엔진은 연산량의 몫만 알려 준다. 넘어간 연산이 몇 개인지는 알 길이 없다.
    ValueRow(R.string.diag_fallback, null)
    ValueRow(R.string.diag_rtf, measured.realTimeFactor?.let { "%.3f".format(locale, it) })
    ValueRow(R.string.diag_audio, durationText(measured.audioMillis))
    ValueRow(R.string.diag_compute, stringResource(R.string.diag_seconds, measured.computeMillis / 1000.0))
    ValueRow(R.string.diag_open, stringResource(R.string.diag_seconds, measured.openMillis / 1000.0))
    ValueRow(R.string.diag_peak, measured.peakMemoryBytes?.let(resources::sizeText))
    ValueRow(R.string.diag_thermal_change, "${thermalText(measured.thermalBefore)} → ${thermalText(measured.thermalAfter)}")
    ModelRows(measured.modelId, measured.precision, measured.modelRevision, measured.modelSha256)
    ValueRow(R.string.diag_runtime, measured.runtime)
    ValueRow(R.string.diag_settings, measured.settings)
}

@Composable
internal fun ModelRows(id: String, precision: String, revision: String, sha256: String) {
    ValueRow(R.string.diag_model, "$id · $precision")
    ValueRow(R.string.diag_revision, revision)
    ValueRow(R.string.diag_sha256, sha256)
}

/** `PowerManager.THERMAL_STATUS_*` 의 번호와 이름. */
internal fun thermalText(status: Int): String = "$status ${THERMAL_NAMES.getOrElse(status) { "" }}".trim()

private val THERMAL_NAMES = listOf("NONE", "LIGHT", "MODERATE", "SEVERE", "CRITICAL", "EMERGENCY", "SHUTDOWN")
