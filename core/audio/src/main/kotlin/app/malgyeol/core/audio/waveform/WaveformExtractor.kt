package app.malgyeol.core.audio.waveform

import app.malgyeol.core.audio.capture.LevelMeter
import app.malgyeol.core.audio.wav.WavReader
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

/** 녹음 전체를 훑어 재생 화면용 파형을 만든다. */
object WaveformExtractor {
    /**
     * [bins] 칸으로 나눈 높이 0..1. 녹음이 칸 수보다 짧으면 그만큼 적게 나온다.
     *
     * @param isActive 거짓을 돌려주면 도중에 그만둔다. 몇 시간짜리 녹음을 읽다가 화면을 닫는 경우다.
     */
    @Throws(IOException::class)
    fun extract(wav: File, bins: Int, isActive: () -> Boolean = { true }): FloatArray = WavReader(wav).use { reader ->
        val binCount = minOf(bins.toLong(), reader.frames).toInt()
        if (binCount == 0) return FloatArray(0)
        val heights = FloatArray(binCount)
        val meter = LevelMeter()
        val frameBytes = reader.format.frameBytes
        val buffer = ByteArray(BUFFER_FRAMES * frameBytes)
        var frame = 0L
        var bin = 0
        while (true) {
            val read = reader.read(buffer)
            if (read < 0) break
            if (!isActive()) throw CancellationException("파형 만들기를 그만두었다")
            var offset = 0
            while (offset < read) {
                val binEnd = (bin + 1L) * reader.frames / binCount
                val take = minOf(binEnd - frame, ((read - offset) / frameBytes).toLong()).toInt()
                meter.add(buffer, offset, take * frameBytes)
                offset += take * frameBytes
                frame += take
                if (frame == binEnd) heights[bin++] = meter.take().waveformHeight()
            }
        }
        heights
    }

    private const val BUFFER_FRAMES = 64 * 1024
}
