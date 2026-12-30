package app.malgyeol.feature.settings.advanced

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.processing.devicesText
import app.malgyeol.core.processing.measure.EngineMeasurement
import app.malgyeol.core.ui.ValueRow
import app.malgyeol.core.ui.currentLocale
import app.malgyeol.core.ui.dateText
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.sizeText
import app.malgyeol.core.ui.timeText
import app.malgyeol.core.ui.toLocalDateTime
import app.malgyeol.feature.settings.R

/** 이름과 값 한 줄. [value] 가 null 이면 「모름」이라고 적는다. 어림한 값으로 채우지 않는다. */
@Composable
internal fun ValueRow(@StringRes label: Int, value: String?) =
    ValueRow(stringResource(label), value ?: stringResource(R.string.diag_unknown))

/** 한 번 돌린 것의 측정값. 진단과 벤치마크가 같은 꼴로 보여 준다. */
@Composable
internal fun MeasurementRows(measured: EngineMeasurement) {
    val resources = LocalResources.current
    val locale = currentLocale()
    val finishedAt = measured.finishedAtMillis.toLocalDateTime()
    ValueRow(R.string.diag_finished_at, "${finishedAt.dateText(locale)} ${finishedAt.timeText(locale)}")
    ValueRow(R.string.diag_device, measured.device?.let { "${it.name} · ${measured.deviceName}" })
    if (measured.audioMillisByDevice.size > 1) ValueRow(R.string.diag_devices, resources.devicesText(measured.audioMillisByDevice))
    measured.npuFailure?.let { ValueRow(R.string.diag_npu_failure, it) }
    ValueRow(
        R.string.diag_share,
        when (measured.device) {
            null -> null
            // 연산량은 알 수 없지만 무엇을 어디서 하는지는 정해져 있다.
            ComputeDevice.NPU -> stringResource(R.string.diag_share_npu)
            else -> measured.acceleratorShare?.let { stringResource(R.string.diag_share_value, it * 100, (1 - it) * 100) }
        },
    )
    // 엔진은 연산량의 몫만 알려 준다. 넘어간 연산이 몇 개인지는 알 길이 없다.
    ValueRow(R.string.diag_fallback, null)
    ValueRow(R.string.diag_rtf, measured.realTimeFactor?.let { "%.3f".format(locale, it) })
    ValueRow(R.string.diag_audio, durationText(measured.audioMillis))
    ValueRow(R.string.diag_compute, stringResource(R.string.diag_seconds, measured.computeMillis / 1000.0))
    ValueRow(R.string.diag_open, stringResource(R.string.diag_seconds, measured.openMillis / 1000.0))
    ValueRow(R.string.diag_rest, stringResource(R.string.diag_seconds, measured.restMillis / 1000.0))
    ValueRow(R.string.diag_rests, measured.rests?.let { stringResource(R.string.diag_rests_value, it.count, it.millis / 1000.0) })
    ValueRow(R.string.diag_peak, measured.peakMemoryBytes?.let(resources::sizeText))
    ValueRow(R.string.diag_thermal_change, "${thermalText(measured.thermalBefore)} → ${thermalText(measured.thermalAfter)}")
    ModelRows(measured.modelId, measured.precision, measured.modelRevision, measured.modelSha256)
    measured.npuModel?.let {
        ValueRow(R.string.diag_npu_model, it.id)
        ValueRow(R.string.diag_revision, it.revision)
        ValueRow(R.string.diag_sha256, it.sha256)
    }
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
