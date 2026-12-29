package app.malgyeol.feature.recording

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.malgyeol.core.audio.capture.CapturePhase
import app.malgyeol.core.audio.capture.Interruption
import app.malgyeol.core.audio.capture.StopReason
import app.malgyeol.core.audio.device.MicrophoneKind
import app.malgyeol.core.audio.recorder.RecorderState
import app.malgyeol.core.audio.recorder.StartFailure
import app.malgyeol.core.ui.R as UiR

// 화면과 알림이 같은 말을 쓰도록 상태를 글로 바꾸는 규칙을 한곳에 둔다.

@StringRes
internal fun RecorderState.Active?.headline(): Int = when {
    this == null -> R.string.recording_status_starting
    isStopping -> R.string.recording_status_saving
    else -> when (status.phase) {
        CapturePhase.RECORDING -> R.string.recording_status_running
        CapturePhase.PAUSED -> R.string.recording_status_paused
        CapturePhase.INTERRUPTED -> when (status.interruption) {
            Interruption.DEVICE_LOST -> R.string.recording_status_device_lost
            Interruption.SILENCED_BY_SYSTEM, null -> R.string.recording_status_silenced
        }
    }
}

/** 사용자가 스스로 끝냈으면 알릴 말이 없다. */
@StringRes
internal fun StopReason.message(): Int? = when (this) {
    StopReason.USER -> null
    StopReason.WRITE_FAILED -> R.string.recording_ended_write_failed
    StopReason.STORAGE_FULL -> R.string.recording_ended_storage
}

@StringRes
internal fun StartFailure.message(): Int = when (this) {
    StartFailure.STORAGE_FULL -> R.string.recording_failed_storage
    StartFailure.MICROPHONE_UNAVAILABLE -> R.string.recording_failed_microphone
    StartFailure.NOT_ALLOWED -> R.string.recording_failed_not_allowed
}

@StringRes
internal fun MicrophoneKind.label(): Int = when (this) {
    MicrophoneKind.BUILT_IN -> R.string.recording_microphone_built_in
    MicrophoneKind.WIRED -> R.string.recording_microphone_wired
    MicrophoneKind.USB -> R.string.recording_microphone_usb
    MicrophoneKind.BLUETOOTH -> R.string.recording_microphone_bluetooth
}

@DrawableRes
internal fun MicrophoneKind.icon(): Int = when (this) {
    MicrophoneKind.BUILT_IN -> UiR.drawable.ic_mic
    MicrophoneKind.WIRED -> UiR.drawable.ic_headset_mic
    MicrophoneKind.USB -> UiR.drawable.ic_usb
    MicrophoneKind.BLUETOOTH -> UiR.drawable.ic_bluetooth
}
