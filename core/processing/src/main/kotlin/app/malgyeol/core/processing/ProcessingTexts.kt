package app.malgyeol.core.processing

import android.content.res.Resources
import androidx.annotation.StringRes
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.ui.durationText

/** 어디쯤인지 한마디로. 목록, 결과 화면, 알림이 같은 말을 쓴다. */
@StringRes
fun ProcessingStatus.Unfinished.title(): Int = when (this) {
    is ProcessingStatus.Queued -> R.string.processing_queued
    is ProcessingStatus.Running -> when (stage) {
        RunStage.TRANSCRIBE -> R.string.processing_transcribing
        RunStage.DIARIZE -> R.string.processing_diarizing
    }
    is ProcessingStatus.Paused -> when (reason) {
        PauseReason.MODEL -> R.string.processing_waits_for_model
        PauseReason.CHARGER -> R.string.processing_waits_for_charger
        // 저절로 이어지지 않는다. 쉬는 중이라고 하면 끝없이 기다리게 된다.
        PauseReason.INTERRUPTED -> R.string.processing_cancelled
        PauseReason.HEAT, PauseReason.RECORDING, PauseReason.HEAD_START, PauseReason.TIME_LIMIT -> R.string.processing_paused
    }
    is ProcessingStatus.Cancelled -> R.string.processing_cancelled
    is ProcessingStatus.Failed -> when (stage) {
        RunStage.TRANSCRIBE -> R.string.processing_transcribe_failed
        RunStage.DIARIZE -> R.string.processing_diarize_failed
    }
}

/** 왜 쉬는지. */
@StringRes
fun PauseReason.message(): Int = when (this) {
    PauseReason.HEAT -> R.string.processing_paused_heat
    PauseReason.RECORDING, PauseReason.HEAD_START -> R.string.processing_paused_recording
    PauseReason.TIME_LIMIT -> R.string.processing_paused_time_limit
    PauseReason.INTERRUPTED -> R.string.processing_paused_interrupted
    PauseReason.MODEL -> R.string.processing_paused_model
    PauseReason.CHARGER -> R.string.processing_paused_charger
}

@StringRes
fun TranscriptStyle.label(): Int = when (this) {
    TranscriptStyle.VERBATIM -> R.string.processing_style_verbatim
    TranscriptStyle.CLEAN -> R.string.processing_style_clean
}

/** 「NPU 11분 50초 · CPU 12초」. 장치마다 처리한 소리의 길이다. null 열쇠는 어디서 돌았는지 모르는 것이다. */
fun Resources.devicesText(millisByDevice: Map<out ComputeDevice?, Long>): String =
    millisByDevice.entries.sortedByDescending { it.value }.joinToString(" · ") { (device, millis) ->
        "${device?.name ?: getString(R.string.processing_device_unknown)} ${durationText(millis)}"
    }
