package app.malgyeol.core.audio.capture

import app.malgyeol.core.audio.PcmFormat

/** 최근 몇 초의 파형을 고리 버퍼에 담는다. 한 스레드에서만 쓴다. */
internal class LiveWaveform(format: PcmFormat) {
    private val binBytes = format.millisToFrames(CaptureMeter.WAVEFORM_BIN_MILLIS.toLong()).toInt() * format.frameBytes
    private val meter = LevelMeter()
    private val bins = FloatArray(CaptureMeter.WAVEFORM_BINS)
    private var binCount = 0L
    private var binFilled = 0
    private var deadMillis = 0L

    /** 표본이 오래 전부 0 이면 참. 조용한 방의 마이크도 0 만 내지는 않는다. */
    val isInputDead: Boolean get() = deadMillis >= DEAD_INPUT_MILLIS

    /** 칸이 찰 때마다 [onBin] 을 부른다. 블록 크기와 칸 크기가 어긋나도 된다. */
    fun add(pcm: ByteArray, byteCount: Int, onBin: (SoundLevel) -> Unit) {
        var offset = 0
        while (offset < byteCount) {
            val take = minOf(binBytes - binFilled, byteCount - offset)
            meter.add(pcm, offset, take)
            offset += take
            binFilled += take
            if (binFilled == binBytes) onBin(closeBin())
        }
    }

    /** 오래된 것부터 늘어놓은 사본. */
    fun snapshot(): FloatArray {
        val count = minOf(binCount, bins.size.toLong()).toInt()
        return FloatArray(count) { bins[((binCount - count + it) % bins.size).toInt()] }
    }

    private fun closeBin(): SoundLevel {
        val level = meter.take()
        binFilled = 0
        bins[(binCount % bins.size).toInt()] = level.waveformHeight()
        binCount++
        deadMillis = if (level.peakDb <= SoundLevel.FLOOR_DB) deadMillis + CaptureMeter.WAVEFORM_BIN_MILLIS else 0
        return level
    }

    private companion object {
        const val DEAD_INPUT_MILLIS = 3_000
    }
}
