package app.malgyeol.core.audio.waveform

import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.sinePcm
import app.malgyeol.core.audio.wav.WavWriter
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WaveformExtractorTest {
    @get:Rule val folder = TemporaryFolder()
    private val format = PcmFormat(48_000)

    private fun wav(vararg parts: ByteArray): File = File(folder.root, "audio.wav").also { file ->
        WavWriter.create(file, format).apply { parts.forEach { append(it, it.size) } }.finish()
    }

    @Test
    fun `큰 구간과 조용한 구간이 제자리에 나온다`() {
        val quiet = ByteArray(48_000 * 2)
        val loud = sinePcm(format, 48_000, amplitude = 0.9)
        val heights = WaveformExtractor.extract(wav(quiet, loud, quiet, loud), bins = 8)
        assertThat(heights.toList().map { it > 0.5f })
            .containsExactly(false, false, true, true, false, false, true, true).inOrder()
    }

    @Test
    fun `나누어떨어지지 않는 길이도 모든 칸이 찬다`() {
        val heights = WaveformExtractor.extract(wav(sinePcm(format, 100_003, amplitude = 0.5)), bins = 777)
        assertThat(heights).hasLength(777)
        assertThat(heights.min()).isGreaterThan(0.5f)
    }

    @Test
    fun `빈 녹음은 빈 파형이다`() {
        assertThat(WaveformExtractor.extract(wav(), bins = 100)).isEmpty()
    }

    @Test
    fun `화면을 닫으면 도중에 그만둔다`() {
        val file = wav(ByteArray(48_000 * 2 * 10))
        assertThrows(CancellationException::class.java) { WaveformExtractor.extract(file, 100) { false } }
    }
}
