package app.malgyeol.core.audio.wav

import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.countingPcm
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import javax.sound.sampled.AudioSystem
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WavRepairTest {
    @get:Rule val folder = TemporaryFolder()
    private val format = PcmFormat(48_000)
    private val wav get() = File(folder.root, "audio.wav")

    @Test
    fun `정상으로 끝낸 파일은 표준 WAV 로 읽히고 표본이 그대로다`() {
        val pcm = countingPcm(0, 48_000)
        val writer = WavWriter.create(wav, format)
        writer.append(pcm, pcm.size)
        assertThat(writer.finish()).isEqualTo(48_000)

        // JDK 의 WAV 해석기는 우리 코드와 무관하다.
        AudioSystem.getAudioInputStream(wav).use { stream ->
            assertThat(stream.format.sampleRate).isEqualTo(48_000f)
            assertThat(stream.frameLength).isEqualTo(48_000)
            assertThat(stream.readBytes()).isEqualTo(pcm)
        }
    }

    @Test
    fun `끝내지 못한 파일을 되살리면 쓴 표본이 모두 남는다`() {
        val pcm = countingPcm(0, 96_000)
        WavWriter.create(wav, format).append(pcm, pcm.size) // finish 도 close 도 하지 않는다.

        val repaired = WavRepair.repair(wav, format)

        assertThat(repaired).isEqualTo(RepairedWav(format, 96_000))
        assertThat(readAll(wav)).isEqualTo(pcm)
    }

    @Test
    fun `반쪽만 써진 마지막 프레임만 잘라 낸다`() {
        val pcm = countingPcm(0, 1_000)
        WavWriter.create(wav, format).append(pcm, pcm.size)
        wav.appendBytes(byteArrayOf(0x55))

        assertThat(WavRepair.repair(wav, format).frames).isEqualTo(1_000)
        assertThat(wav.length()).isEqualTo(WavHeader.SIZE + 2_000)
        assertThat(readAll(wav)).isEqualTo(pcm)
    }

    @Test
    fun `되살리기는 여러 번 해도 같고 온전한 파일을 바꾸지 않는다`() {
        val pcm = countingPcm(0, 5_000)
        WavWriter.create(wav, format).apply { append(pcm, pcm.size) }.finish()
        val before = wav.readBytes()

        WavRepair.repair(wav, format)
        WavRepair.repair(wav, format)

        assertThat(wav.readBytes()).isEqualTo(before)
    }

    @Test
    fun `머리가 0으로 지워졌으면 적어 둔 형식으로 되살린다`() {
        val pcm = countingPcm(0, 2_000)
        WavWriter.create(wav, format).append(pcm, pcm.size)
        RandomAccessFile(wav, "rw").use { it.write(ByteArray(WavHeader.SIZE)) }

        assertThat(WavRepair.repair(wav, format)).isEqualTo(RepairedWav(format, 2_000))
        assertThat(readAll(wav)).isEqualTo(pcm)
    }

    @Test
    fun `표본이 없는 파일은 0프레임으로 알려 준다`() {
        wav.writeBytes(ByteArray(10))
        assertThat(WavRepair.repair(wav, format).frames).isEqualTo(0)
    }

    @Test
    fun `4GB 를 넘으면 RF64 로 쓰고 길이를 잃지 않는다`() {
        WavWriter.create(wav, format).close()
        val frames = 5L * 1024 * 1024 * 1024 / 2
        // 실제로 5GB 를 쓰지 않도록 빈 자리만 늘린다.
        RandomAccessFile(wav, "rw").use { it.setLength(WavHeader.SIZE + frames * 2) }

        assertThat(WavRepair.repair(wav, format).frames).isEqualTo(frames)

        val head = ByteArray(16).also { bytes -> wav.inputStream().use { it.read(bytes) } }
        assertThat(String(head, 0, 4)).isEqualTo("RF64")
        assertThat(String(head, 12, 4)).isEqualTo("ds64")
        WavReader(wav).use { assertThat(it.frames).isEqualTo(frames) }
    }

    @Test
    fun `이미 있는 녹음은 덮어쓰지 않는다`() {
        WavWriter.create(wav, format).finish()
        assertThrows(IOException::class.java) { WavWriter.create(wav, format) }
    }

    private fun readAll(file: File): ByteArray = WavReader(file).use { reader ->
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4_096)
        while (true) {
            val read = reader.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
        }
        out.toByteArray()
    }
}
