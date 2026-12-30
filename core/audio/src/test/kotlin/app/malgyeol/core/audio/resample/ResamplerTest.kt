package app.malgyeol.core.audio.resample

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Test

class ResamplerTest {
    /**
     * 기준은 `scripts/audio/make_resampler_reference.py` 가 만든다.
     *
     * 44.1kHz 에서는 soxr 자신이 이론값과 -77.6 dB 만큼 다르다. 거기서 더 가까울 수는 없다.
     */
    @Test
    fun `통과대역에서 이론값과 soxr 에 맞는다`() {
        val limits = mapOf(
            48_000 to mapOf("exact" to -100.0, "soxr-vhq" to -110.0),
            44_100 to mapOf("exact" to -100.0, "soxr-vhq" to -77.0),
        )
        for ((rate, references) in limits) {
            val bytes = resource("in-band-$rate.s16")
            val input = FloatArray(bytes.remaining() / 2) { bytes.getShort() / 32768f }
            val actual = resample(input, rate)
            for ((name, limit) in references) {
                val expected = resource("in-band-$rate-$name.f32").asFloatBuffer().let { FloatArray(it.remaining()).also(it::get) }
                assertThat(actual.size).isEqualTo(expected.size)
                val error = db(rms(FloatArray(actual.size) { actual[it] - expected[it] }) / rms(expected))
                println("resampler vs $name, $rate Hz: %.1f dB".format(error))
                assertWithMessage("$rate Hz, $name").that(error).isLessThan(limit)
            }
        }
    }

    @Test
    fun `나이퀴스트 위의 소리가 접혀 들어오지 않는다`() {
        for (rate in listOf(48_000, 44_100)) {
            for (frequency in listOf(8_050.0, 9_000.0, 12_345.0, 16_000.0, 20_000.0)) {
                val leaked = db(rms(middle(resample(tone(frequency, rate), rate))) / TONE_RMS)
                assertWithMessage("$rate Hz 의 $frequency Hz").that(leaked).isLessThan(-95.0)
            }
        }
    }

    @Test
    fun `말소리 대역의 크기와 시각이 그대로다`() {
        for (rate in listOf(48_000, 44_100, 32_000)) {
            for (frequency in listOf(50.0, 440.0, 3_000.0, 7_250.0)) {
                val actual = resample(tone(frequency, rate), rate)
                val wanted = tone(frequency, 16_000)
                val shared = minOf(actual.size, wanted.size)
                val error = db(rms(middle(FloatArray(shared) { actual[it] - wanted[it] })) / TONE_RMS)
                assertWithMessage("$rate Hz 의 $frequency Hz").that(error).isLessThan(-85.0)
            }
        }
    }

    @Test
    fun `조각의 크기를 바꿔도 표본 하나 다르지 않다`() {
        val random = Random(7)
        val input = FloatArray(50_000) { random.nextFloat() - 0.5f }
        for (rate in listOf(48_000, 44_100)) {
            val whole = resample(input, rate)
            assertThat(resample(input, rate) { 1 + random.nextInt(3_000) }).isEqualTo(whole)
            assertThat(resample(input, rate) { 1 }).isEqualTo(whole)
        }
    }

    @Test
    fun `아주 짧거나 빈 입력도 정한 개수만 낸다`() {
        for (frames in listOf(0, 1, 2, 3, 4, 100)) {
            assertThat(resample(FloatArray(frames), 48_000).size).isEqualTo((frames + 2) / 3)
        }
    }

    @Test
    fun `정해졌다고 한 개수는 끝맺지 않고 나오는 것과 정확히 같다`() {
        val random = Random(3)
        for (rate in listOf(48_000, 44_100, 32_000, 16_000, 8_000)) for (frames in listOf(0, 1, 50, 333, 5_000, 20_011)) {
            var made = 0L
            val resampler = Resampler(rate, 16_000)
            resampler.process(FloatArray(frames) { random.nextFloat() }, frames) { _, count -> made += count }
            assertWithMessage("$rate Hz, $frames 개").that(resampler.settledFrames(frames.toLong())).isEqualTo(made)
        }
    }

    @Test
    fun `가운데서 시작해도 처음부터 한 것과 표본 하나 다르지 않다`() {
        val random = Random(5)
        val input = FloatArray(60_000) { random.nextFloat() - 0.5f }
        for (rate in listOf(48_000, 44_100, 32_000, 16_000, 8_000)) {
            val whole = resample(input, rate)
            for (output in listOf(0, 1, 77, 5_000, whole.size / 2 + 1, whole.size - 1)) {
                val start = Resampler(rate, 16_000).startFor(output.toLong())
                val tail = resample(input.copyOfRange(start.inputFrame.toInt(), input.size), rate)
                assertWithMessage("$rate Hz, $output 번부터").that(tail.drop(start.skippedOutputs.toInt()))
                    .isEqualTo(whole.drop(output))
                assertThat(start.skippedOutputs).isLessThan(1_000) // 앞을 헛되이 다시 하지 않는다
            }
        }
    }

    private fun resample(input: FloatArray, rate: Int, nextSize: () -> Int = { 4_096 }): FloatArray {
        val resampler = Resampler(rate, 16_000)
        val out = ArrayList<Float>()
        val sink = { samples: FloatArray, count: Int -> for (i in 0 until count) out += samples[i] }
        var at = 0
        while (at < input.size) {
            val count = minOf(nextSize(), input.size - at)
            resampler.process(input.copyOfRange(at, at + count), count, sink)
            at += count
        }
        resampler.finish(sink)
        return out.toFloatArray()
    }

    private fun tone(frequency: Double, rate: Int) =
        FloatArray(rate / 2) { (AMPLITUDE * sin(2 * PI * frequency * it / rate)).toFloat() }

    /** 갑자기 시작하고 끝나는 자리를 뺀 가운데. */
    private fun middle(samples: FloatArray) = samples.copyOfRange(800, samples.size - 800)

    private fun rms(samples: FloatArray) = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)

    private fun db(ratio: Double) = 20 * log10(ratio)

    private fun resource(name: String): ByteBuffer =
        ByteBuffer.wrap(checkNotNull(javaClass.getResourceAsStream("/resample/$name")).readBytes()).order(ByteOrder.LITTLE_ENDIAN)

    private companion object {
        const val AMPLITUDE = 0.5
        val TONE_RMS = AMPLITUDE / sqrt(2.0)
    }
}
