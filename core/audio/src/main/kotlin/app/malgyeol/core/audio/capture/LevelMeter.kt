package app.malgyeol.core.audio.capture

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/** 한 구간의 소리 크기. dBFS 이고 0 이 가장 크다. */
data class SoundLevel(val rmsDb: Float, val peakDb: Float) {
    val isClipping: Boolean get() = peakDb >= CLIPPING_DB

    /** 파형 막대의 높이 0..1. 작은 말소리도 보이도록 -60dB 부터 0dB 를 편다. */
    fun waveformHeight(): Float = ((rmsDb + WAVEFORM_RANGE_DB) / WAVEFORM_RANGE_DB).coerceIn(0f, 1f)

    companion object {
        const val FLOOR_DB = -96f
        private const val CLIPPING_DB = -0.1f
        private const val WAVEFORM_RANGE_DB = 60f
        val SILENCE = SoundLevel(FLOOR_DB, FLOOR_DB)
    }
}

/** 16비트 표본을 모아 [SoundLevel] 을 낸다. */
class LevelMeter {
    private var sumOfSquares = 0.0
    private var samples = 0L
    private var peak = 0

    fun add(pcm: ByteArray, offset: Int, byteCount: Int) {
        var i = offset
        val end = offset + byteCount
        while (i + 1 < end) {
            val sample = (pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)
            sumOfSquares += sample.toDouble() * sample
            peak = maxOf(peak, abs(sample))
            i += 2
        }
        samples += byteCount / 2
    }

    /** 지금까지 모은 값을 내고 비운다. */
    fun take(): SoundLevel {
        val level = if (samples == 0L) {
            SoundLevel.SILENCE
        } else {
            SoundLevel(toDb(sqrt(sumOfSquares / samples)), toDb(peak.toDouble()))
        }
        sumOfSquares = 0.0
        samples = 0
        peak = 0
        return level
    }

    private fun toDb(amplitude: Double): Float =
        if (amplitude <= 0.0) {
            SoundLevel.FLOOR_DB
        } else {
            (20 * log10(amplitude / FULL_SCALE)).toFloat().coerceIn(SoundLevel.FLOOR_DB, 0f)
        }

    private companion object {
        const val FULL_SCALE = 32768.0
    }
}
