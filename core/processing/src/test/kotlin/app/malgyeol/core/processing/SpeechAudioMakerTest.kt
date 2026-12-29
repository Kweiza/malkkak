package app.malgyeol.core.processing

import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.wav.WavWriter
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeechAudioMakerTest {
    @get:Rule val folder = TemporaryFolder()
    private val maker = SpeechAudioMaker { Long.MAX_VALUE }
    private val target by lazy { File(folder.root, "speech.wav") }

    /** 채널마다 크기가 다른 440Hz. */
    private fun record(rate: Int, channels: Int, frames: Int): File = File(folder.root, "$rate-$channels.wav").also { file ->
        val buffer = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) for (c in 0 until channels) {
            buffer.putShort((sin(2 * PI * 440 * i / rate) * 16_000 / (c + 1)).toInt().toShort())
        }
        WavWriter.create(file, PcmFormat(rate, channels)).run { append(buffer.array(), buffer.capacity()); finish() }
    }

    private fun samples(file: File): FloatArray {
        val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray((bytes.capacity() - 44) / 4) { bytes.getFloat(44 + it * 4) }
    }

    @Test
    fun `어떤 표본율과 채널이든 16kHz 모노로 같은 소리가 된다`() {
        for ((rate, channels) in listOf(48_000 to 1, 44_100 to 1, 16_000 to 1, 48_000 to 2)) {
            target.delete()
            val audio = maker.make(record(rate, channels, frames = rate * 2), target)
            assertThat(audio.totalSamples).isEqualTo(32_000)
            val made = samples(target)
            assertThat(made.size).isEqualTo(32_000)
            val amplitude = 16_000 / 32_768.0 * if (channels == 2) 0.75 else 1.0
            for (i in 1_000 until 31_000 step 37) {
                assertThat(abs(made[i] - amplitude * sin(2 * PI * 440 * i / 16_000))).isLessThan(1e-4)
            }
        }
    }

    @Test
    fun `머리는 표준 float32 WAV 이고 크기가 맞는다`() {
        maker.make(record(48_000, 1, 48_000), target)
        val head = ByteBuffer.wrap(target.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertThat(target.length()).isEqualTo(44 + 16_000 * 4)
        assertThat(head.getInt(4)).isEqualTo(target.length() - 8)
        assertThat(head.getShort(20)).isEqualTo(3)
        assertThat(head.getInt(24)).isEqualTo(16_000)
        assertThat(head.getInt(40)).isEqualTo(16_000 * 4)
    }

    @Test
    fun `온전한 것은 다시 만들지 않고 쓰다 만 것은 버린다`() {
        val source = record(48_000, 1, 48_000)
        maker.make(source, target)
        val made = target.readBytes()
        target.setLastModified(1_000)
        maker.make(source, target)
        assertThat(target.lastModified()).isEqualTo(1_000)

        target.delete()
        File(target.path + ".part").writeBytes(ByteArray(100))
        maker.make(source, target)
        assertThat(target.readBytes()).isEqualTo(made)
        assertThat(File(target.path + ".part").exists()).isFalse()
    }

    @Test
    fun `공간이 모자라거나 원본이 없으면 까닭을 말한다`() {
        val source = record(48_000, 1, 48_000)
        val full = assertThrows(EngineException::class.java) { SpeechAudioMaker { 1_000 }.make(source, target) }
        assertThat(full.failure).isEqualTo(EngineFailure.STORAGE_FULL)
        val missing = assertThrows(EngineException::class.java) { maker.make(File(folder.root, "없음.wav"), target) }
        assertThat(missing.failure).isEqualTo(EngineFailure.AUDIO_UNREADABLE)
        assertThat(target.exists()).isFalse()
    }

    @Test
    fun `도중에 취소하면 아무것도 남기지 않는다`() {
        val source = record(48_000, 1, 480_000)
        var calls = 0
        assertThrows(IllegalStateException::class.java) { maker.make(source, target) { check(++calls < 3) } }
        assertThat(folder.root.list()).asList().containsExactly(source.name)
    }
}
