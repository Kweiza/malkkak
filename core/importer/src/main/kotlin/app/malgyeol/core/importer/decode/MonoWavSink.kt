package app.malgyeol.core.importer.decode

import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.resample.Resampler
import app.malgyeol.core.audio.wav.WavWriter
import app.malgyeol.core.importer.ImportException
import app.malgyeol.core.importer.ImportProblem
import app.malgyeol.core.importer.SpaceGuard
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** 다 쓴 소리. [source] 는 처음 만난 원래 소리의 모양이다. */
internal data class DecodedWav(
    val format: PcmFormat,
    val frames: Long,
    val declared: DeclaredLength?,
    val source: PcmLayout,
) {
    val durationMillis: Long get() = format.framesToMillis(frames)
}

/**
 * 해독한 소리를 이 앱의 녹음과 같은 꼴(16비트 모노 WAV)로 쓴다.
 *
 * 표본율은 원래 것을 지키고, 녹음에 쓰는 가장 높은 값인 48kHz 를 넘을 때만 낮춘다.
 */
internal class MonoWavSink(
    private val target: File,
    private val space: SpaceGuard,
    private val checkActive: () -> Unit,
    private val onProgress: (decodedMillis: Long, declaredMillis: Long?) -> Unit,
) : DecodedAudio, Closeable {
    private class Input(val layout: PcmLayout, val resampler: Resampler?) {
        val mixer = MonoMixer(layout)
    }

    private val timeline = Timeline()
    private var declared: DeclaredLength? = null
    private var first: PcmLayout? = null
    private var input: Input? = null
    private var writer: WavWriter? = null
    private var bytes = ByteArray(0)

    override fun begin(declared: DeclaredLength?) {
        this.declared = declared
    }

    override fun format(layout: PcmLayout) {
        if (layout == input?.layout) return
        if (layout.sampleRateHz !in RATES_HZ || layout.channels > MAX_CHANNELS) throw unsupported(layout)
        input?.resampler?.finish(::write)
        val rate = (writer ?: create(layout)).format.sampleRateHz
        input = Input(layout, if (layout.sampleRateHz == rate) null else resampler(layout, rate))
    }

    /** 변환표는 두 표본율의 공약수가 작을수록 커진다. 깨진 머리에 적힌 192001Hz 같은 값이면 수백 MB 가 된다. */
    private fun resampler(layout: PcmLayout, rate: Int): Resampler {
        if (layout.sampleRateHz !in STANDARD_RATES_HZ || rate !in STANDARD_RATES_HZ) throw unsupported(layout)
        return Resampler(layout.sampleRateHz, rate)
    }

    private fun unsupported(layout: PcmLayout) =
        ImportException(ImportProblem.UNSUPPORTED, IOException("표본율 ${layout.sampleRateHz}, 채널 ${layout.channels}"))

    private fun create(layout: PcmLayout): WavWriter {
        first = layout
        return WavWriter.create(target, PcmFormat(minOf(layout.sampleRateHz, MAX_RATE_HZ))).also { writer = it }
    }

    override fun pcm(bytes: ByteBuffer, presentationMicros: Long) {
        val input = checkNotNull(input) { "소리의 모양을 알기 전에 표본이 왔다" }
        val rate = input.layout.sampleRateHz
        val frames = input.mixer.mix(bytes)
        val end = declared?.takeIf { !it.isEstimated }?.micros
        val gap = timeline.gapBefore(presentationMicros, frames * MICROS / rate, end)
        if (gap > 0) input.pushSilence(gap * rate / MICROS)
        input.push(input.mixer.mono, frames)
        writer?.let { onProgress(it.format.framesToMillis(it.frames), declared?.millis) }
    }

    private fun Input.pushSilence(frames: Long) {
        val silence = FloatArray(minOf(frames, SILENCE_FRAMES).toInt())
        var left = frames
        while (left > 0) {
            checkActive()
            val count = minOf(left, SILENCE_FRAMES).toInt()
            push(silence, count)
            left -= count
        }
    }

    private fun Input.push(samples: FloatArray, count: Int) {
        if (resampler == null) write(samples, count) else resampler.process(samples, count, ::write)
    }

    private fun write(samples: FloatArray, count: Int) {
        val size = count * PcmFormat.BYTES_PER_SAMPLE
        if (bytes.size < size) bytes = ByteArray(size)
        for (i in 0 until count) {
            // Math.round 는 수가 아닌 값(NaN)을 0 으로 만든다. 깨진 float WAV 에 들어 있기도 하다.
            val sample = Math.round(samples[i] * FULL_SCALE).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            bytes[2 * i] = sample.toByte()
            bytes[2 * i + 1] = (sample shr 8).toByte()
        }
        space.spend(size)
        checkNotNull(writer).append(bytes, size)
    }

    /** 머리를 채우고 닫는다. 소리가 한 표본도 없었으면 null. */
    fun finish(): DecodedWav? {
        input?.resampler?.finish(::write)
        val writer = writer ?: return null
        val frames = writer.finish()
        return if (frames == 0L) null else DecodedWav(writer.format, frames, declared, checkNotNull(first))
    }

    override fun close() {
        writer?.close()
    }

    private companion object {
        const val MAX_RATE_HZ = 48_000
        const val MAX_CHANNELS = 32
        val RATES_HZ = 4_000..384_000
        val STANDARD_RATES_HZ = setOf(
            8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000,
            64_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000,
        )
        const val MICROS = 1_000_000L
        const val SILENCE_FRAMES = 48_000L
        const val FULL_SCALE = 32_768f
    }
}
