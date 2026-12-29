package app.malgyeol.feature.recording

import androidx.annotation.StringRes
import app.malgyeol.core.audio.capture.CaptureMeter

/** 입력 크기를 한마디로. 말 사이의 짧은 침묵에 흔들리지 않게 최근 3초에서 가장 큰 값을 본다. */
internal enum class InputVerdict(@param:StringRes val label: Int) {
    QUIET(R.string.recording_level_quiet),
    GOOD(R.string.recording_level_good),
    CLIPPING(R.string.recording_level_clipping),
    ;

    companion object {
        private const val RECENT_BINS = 3_000 / CaptureMeter.WAVEFORM_BIN_MILLIS

        /** 파형 높이로 -45dBFS. 이보다 작으면 멀리 있는 말소리가 잡음에 묻히기 쉽다. */
        private const val QUIET_HEIGHT = 0.25f

        fun of(meter: CaptureMeter): InputVerdict {
            val recent = meter.waveform.takeLast(RECENT_BINS)
            return when {
                meter.level.isClipping -> CLIPPING
                (recent.maxOrNull() ?: 0f) < QUIET_HEIGHT -> QUIET
                else -> GOOD
            }
        }
    }
}
