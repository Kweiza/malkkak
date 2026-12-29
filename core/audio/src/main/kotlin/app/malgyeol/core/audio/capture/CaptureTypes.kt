package app.malgyeol.core.audio.capture

import app.malgyeol.core.audio.PcmFormat

enum class CapturePhase { RECORDING, PAUSED, INTERRUPTED }

/** 사용자가 멈추지 않았는데 소리가 들어오지 않는 까닭. */
enum class Interruption {
    /** 통화나 다른 앱이 마이크를 가져가 시스템이 우리에게 무음만 준다. */
    SILENCED_BY_SYSTEM,

    /** 마이크 장치나 오디오 서버를 잃어 다시 여는 중이다. */
    DEVICE_LOST,
}

enum class GapReason { USER_PAUSE, SILENCED_BY_SYSTEM, DEVICE_LOST, OVERRUN }

/** 녹음 시간축의 [positionMillis] 지점에서 실제 시간 [lostMillis] 만큼 소리가 비었다. */
data class CaptureGap(val positionMillis: Long, val lostMillis: Long, val reason: GapReason)

enum class StopReason { USER, STORAGE_FULL, WRITE_FAILED }

data class CaptureStatus(
    val phase: CapturePhase,
    val interruption: Interruption? = null,
    val isStorageLow: Boolean = false,
    /** 표본은 오는데 전부 0 이다. 마이크가 막혔거나 꺼져 있다는 뜻이다. */
    val isInputDead: Boolean = false,
)

/** 화면이 그릴 순간값. [waveform] 은 오래된 것부터, 한 칸이 [WAVEFORM_BIN_MILLIS] 이다. */
class CaptureMeter(
    val elapsedMillis: Long,
    val level: SoundLevel,
    val waveform: FloatArray,
    val remainingMillis: Long?,
) {
    companion object {
        const val WAVEFORM_BIN_MILLIS = 100
        const val WAVEFORM_BINS = 300
        val EMPTY = CaptureMeter(0, SoundLevel.SILENCE, FloatArray(0), null)
    }
}

/** 끝난 녹음. 파일은 이미 닫혔고 재생할 수 있다. */
data class CaptureResult(val format: PcmFormat, val frames: Long, val reason: StopReason) {
    val durationMillis: Long get() = format.framesToMillis(frames)
}
