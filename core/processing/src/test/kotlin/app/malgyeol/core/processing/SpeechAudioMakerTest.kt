package app.malgyeol.core.processing

import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.capture.StoragePolicy
import app.malgyeol.core.audio.wav.WavWriter
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.SpeechAudio
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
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
        // 머리만 남은 녹음은 만들어 보기 전에도 안다.
        val empty = assertThrows(EngineException::class.java) { maker.plan(record(48_000, 2, 0), target) }
        assertThat(empty.failure).isEqualTo(EngineFailure.AUDIO_UNREADABLE)
        assertThat(target.exists()).isFalse()
    }

    @Test
    fun `모자란 크기를 만들 때와 같은 규칙으로 센다`() {
        val source = record(48_000, 1, 48_000)
        val wanted = 44 + 16_000 * 4 + StoragePolicy.RESERVE_BYTES
        var usable = 0L // 공간을 재지 못했을 때도 0 이 온다.
        val maker = SpeechAudioMaker { usable }
        assertThat(maker.shortBytes(source, target)).isEqualTo(wanted)

        usable = wanted - 1
        assertThat(maker.shortBytes(source, target)).isEqualTo(1)
        assertThrows(EngineException::class.java) { maker.make(source, target) }

        // 쓰다 만 것은 먼저 지우므로 그 자리도 쓸 수 있다.
        usable = wanted - 100
        File(target.path + ".part").writeBytes(ByteArray(100))
        assertThat(maker.shortBytes(source, target)).isEqualTo(0)

        usable = wanted
        maker.make(source, target)
        usable = 0
        assertThat(maker.shortBytes(source, target)).isEqualTo(0) // 이미 만들어 두었다.
    }

    @Test
    fun `쓴 것이 메모리에 쌓이지 않게 조금씩 디스크에 내린다`() {
        val source = record(16_000, 1, frames = 5_000_000) // 20MB
        val settled = mutableListOf(0L)
        SpeechAudioMaker(settle = { settled += it.position() }) { Long.MAX_VALUE }.make(source, target)
        val waiting = (settled + target.length()).zipWithNext { from, to -> to - from }
        assertThat(waiting.size).isAtLeast(3)
        assertThat(waiting.max()).isLessThan(9L shl 20)
    }

    @Test
    fun `도중에 취소하면 아무것도 남기지 않는다`() {
        val source = record(48_000, 1, 480_000)
        var calls = 0
        assertThrows(IllegalStateException::class.java) { maker.make(source, target) { check(++calls < 3) } }
        assertThat(folder.root.list()).asList().containsExactly(source.name)
    }

    /** 되풀이되지 않는 소리. 자리가 한 표본만 어긋나도 드러난다. */
    private fun noise(format: PcmFormat, frames: Int) = Random(frames).nextBytes(frames * format.frameBytes)

    private val rates = listOf(PcmFormat(48_000), PcmFormat(44_100), PcmFormat(16_000), PcmFormat(8_000), PcmFormat(48_000, 2))

    @Test
    fun `어디서부터 만들든 온전한 것의 같은 자리와 비트까지 같다`() {
        for (format in rates) {
            val source = File(folder.root, "$format.wav")
            val sound = noise(format, format.sampleRateHz * 5 + 7)
            WavWriter.create(source, format).run { append(sound, sound.size); finish() }
            val whole = maker.make(source, target).let { samples(it.file) }
            maker.discard(target)
            for (from in listOf(1, 80, 16_000, 33_333, whole.size - 1)) {
                val tail = maker.make(source, target, from = from.toLong())
                assertThat(tail.totalSamples).isEqualTo(whole.size)
                assertThat(target.exists()).isFalse() // 온전한 것으로 잘못 알지 않게 이름이 다르다
                val made = samples(tail.file)
                assertThat(made.size).isEqualTo(whole.size)
                assertThat(made.drop(from)).isEqualTo(whole.drop(from))
            }
            maker.discard(target)
            assertThat(folder.root.list()!!.filter { it.startsWith("speech") }).isEmpty()
        }
    }

    @Test
    fun `쓰는 중인 녹음에서 정해졌다고 한 데까지는 끝난 뒤에 만든 것과 비트까지 같다`() {
        for (format in rates) {
            val source = File(folder.root, "$format.wav")
            val sound = noise(format, format.sampleRateHz * 5 + 7)
            val writer = WavWriter.create(source, format)
            val early = ArrayList<Triple<Int, Int, FloatArray>>()
            var written = 0
            for (frames in listOf(3, 1_000, format.sampleRateHz, 12_345, format.sampleRateHz)) {
                writer.append(sound.copyOfRange(written, written + frames * format.frameBytes), frames * format.frameBytes)
                written += frames * format.frameBytes
                val settled = maker.settledSamples(source).toInt()
                // 아직 정해지지 않은 것은 필터가 뒤를 보는 만큼, 0.01초가 안 된다.
                val heard = written / format.frameBytes * 16_000L / format.sampleRateHz
                assertThat(settled.toLong()).isIn(Range.closed((heard - 160).coerceAtLeast(0), heard + 1))
                if (settled == 0) continue
                val from = settled / 3
                val audio = maker.makeSoFar(source, target, from.toLong(), settled.toLong())
                assertThat(audio.isGrowing).isTrue()
                assertThat(audio.totalSamples).isEqualTo(settled)
                early += Triple(from, settled, samples(audio.file))
                assertThrows(IllegalStateException::class.java) { maker.makeSoFar(source, target, 0, settled + 1L) }
            }
            assertThat(early.size).isAtLeast(4)
            writer.append(sound.copyOfRange(written, sound.size), sound.size - written)
            writer.finish()
            maker.discard(target)
            val whole = samples(maker.make(source, target).file)
            for ((from, until, made) in early) {
                assertThat(made.size).isEqualTo(until)
                assertThat(made.toList().subList(from, until)).isEqualTo(whole.toList().subList(from, until))
            }
            maker.discard(target)
        }
    }

    @Test
    fun `뒷부분만 만들 때는 그만큼의 공간만 있으면 되고, 도중에 멈추면 남기지 않는다`() {
        val source = record(48_000, 1, 48_000 * 2)
        val needed = 44 + 1_000 * 4 + StoragePolicy.RESERVE_BYTES
        SpeechAudioMaker { needed }.make(source, target, from = 31_000)
        maker.discard(target)
        val full = assertThrows(EngineException::class.java) { SpeechAudioMaker { needed - 1 }.make(source, target, from = 31_000) }
        assertThat(full.failure).isEqualTo(EngineFailure.STORAGE_FULL)
        assertThrows(IllegalStateException::class.java) { maker.make(source, target, from = 1_000) { error("취소") } }
        assertThrows(IllegalStateException::class.java) { maker.makeSoFar(source, target, 1_000, 20_000) { error("취소") } }
        assertThat(folder.root.list()!!.filter { it.startsWith("speech") }).isEmpty()
    }

    @Test
    fun `녹음하는 동안에는 녹음이 10분을 더 쓸 자리를 남긴다`() {
        val source = record(48_000, 1, 48_000 * 2)
        val needed = 44 + 19_000 * 4L + StoragePolicy(PcmFormat(48_000)).lowBytes
        val made = SpeechAudioMaker { needed }.makeSoFar(source, target, 1_000, 20_000)
        assertThat(made.totalSamples).isEqualTo(20_000)
        val full = assertThrows(EngineException::class.java) { SpeechAudioMaker { needed - 1 }.makeSoFar(source, target, 1_000, 20_000) }
        assertThat(full.failure).isEqualTo(EngineFailure.STORAGE_FULL)
        maker.discard(target)
        SpeechAudioMaker { needed - 1 }.make(source, target, from = 1_000) // 끝난 뒤에는 남길 까닭이 없다
    }

    @Test
    fun `자라는 소리에서는 뒤에 1초가 남은 조각만 쓴다`() {
        val growing = SpeechAudio(target, totalSamples = 160_000, isGrowing = true)
        assertThat(growing.settles(144_000)).isTrue()
        assertThat(growing.settles(144_001)).isFalse()
        assertThat(growing.settles(160_000)).isFalse()
        assertThat(growing.copy(isGrowing = false).settles(160_000)).isTrue()
    }
}
