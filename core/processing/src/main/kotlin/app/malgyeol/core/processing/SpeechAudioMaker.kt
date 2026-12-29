package app.malgyeol.core.processing

import android.annotation.SuppressLint
import app.malgyeol.core.audio.capture.StoragePolicy
import app.malgyeol.core.audio.resample.Resampler
import app.malgyeol.core.audio.wav.WavReader
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.SpeechAudio
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import javax.inject.Inject

/**
 * 원본 녹음에서 엔진이 읽을 16kHz 모노 소리를 만든다. 원본은 읽기만 한다.
 *
 * 조금씩 읽고 조금씩 쓴다. 한 시간이면 약 230MB 이고, 다 쓴 뒤에야 [target][make] 이름이 붙으므로
 * 그 이름의 파일이 있으면 온전한 것이다. 같은 원본에서는 늘 같은 파일이 나온다.
 */
class SpeechAudioMaker internal constructor(private val usableBytes: (File) -> Long) {
    @SuppressLint("UsableSpace")
    @Inject
    constructor() : this(File::getUsableSpace)

    /**
     * @param maxSeconds 앞에서 이만큼만 쓴다.
     * @param checkActive 조각마다 불린다. 취소됐으면 예외를 던진다.
     */
    fun make(source: File, target: File, maxSeconds: Int = Int.MAX_VALUE, checkActive: () -> Unit = {}): SpeechAudio =
        read(source) { reader ->
            val frames = minOf(reader.frames, maxSeconds.toLong() * reader.format.sampleRateHz)
            val resampler = resampler(reader)
            val audio = speech(target, resampler.outputFrames(frames))
            if (!audio.isComplete()) write(reader, frames, resampler, audio, checkActive)
            audio
        }

    /** [make] 가 만들 소리. 파일은 아직 없을 수 있다. */
    fun plan(source: File, target: File): SpeechAudio =
        read(source) { reader -> speech(target, resampler(reader).outputFrames(reader.frames)) }

    private fun speech(target: File, samples: Long): SpeechAudio {
        val audio = SpeechAudio(target, samples)
        if (samples == 0L) throw EngineException(EngineFailure.AUDIO_UNREADABLE, "소리가 없다")
        if (audio.bytes > MAX_WAV_BYTES) throw EngineException(EngineFailure.AUDIO_UNREADABLE, "한 번에 다룰 수 있는 길이를 넘었다")
        return audio
    }

    /** [make] 를 끝까지 하려면 더 비워야 할 크기. 남은 공간을 재지 못하면 하나도 없는 것으로 본다. */
    fun shortBytes(source: File, target: File): Long = shortBytes(plan(source, target))

    /** 쓰다 만 것이 차지한 자리는 쓰기 전에 돌려받으므로 남은 것으로 센다. */
    private fun shortBytes(audio: SpeechAudio): Long {
        if (audio.isComplete()) return 0
        val directory = checkNotNull(audio.file.absoluteFile.parentFile)
        val wanted = audio.bytes - partOf(audio.file).length() + StoragePolicy.RESERVE_BYTES
        return (wanted - usableBytes(directory)).coerceAtLeast(0)
    }

    private fun <T> read(source: File, use: (WavReader) -> T): T = try {
        WavReader(source).use(use)
    } catch (e: IOException) {
        throw EngineException(EngineFailure.AUDIO_UNREADABLE, e.javaClass.simpleName, e)
    }

    private fun resampler(reader: WavReader) = Resampler(reader.format.sampleRateHz, SpeechAudio.SAMPLE_RATE_HZ)

    /** [make] 가 만든 것과 만들다 만 것을 지운다. */
    fun discard(target: File) {
        target.delete()
        partOf(target).delete()
    }

    private fun partOf(target: File) = File(target.path + ".part")

    private fun write(reader: WavReader, frames: Long, resampler: Resampler, audio: SpeechAudio, checkActive: () -> Unit) {
        val partial = partOf(audio.file)
        // 앞서 쓰다 만 것이 차지한 자리부터 돌려받는다.
        partial.delete()
        if (shortBytes(audio) > 0) {
            throw EngineException(EngineFailure.STORAGE_FULL, "${audio.bytes} 바이트가 필요하다")
        }
        try {
            FileOutputStream(partial).channel.use { channel ->
                channel.writeFully(header(audio.totalSamples))
                convert(reader, frames, resampler, channel, checkActive)
                channel.force(true)
            }
            if (!partial.renameTo(audio.file)) throw IOException("이름을 바꾸지 못했다")
        } finally {
            partial.delete()
        }
    }

    private fun convert(reader: WavReader, frames: Long, resampler: Resampler, channel: FileChannel, checkActive: () -> Unit) {
        val channels = reader.format.channels
        val pcm = ByteArray(FRAMES_PER_READ * reader.format.frameBytes)
        val shorts = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val mono = FloatArray(FRAMES_PER_READ)
        var out = ByteBuffer.allocate(0)
        val sink = { samples: FloatArray, count: Int ->
            val bytes = count * SpeechAudio.BYTES_PER_SAMPLE
            if (out.capacity() < bytes) out = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)
            out.clear().limit(bytes)
            out.asFloatBuffer().put(samples, 0, count)
            channel.writeFully(out)
        }
        var remaining = frames
        while (remaining > 0) {
            checkActive()
            val bytes = reader.read(pcm)
            if (bytes < 0) break
            val count = minOf(remaining, (bytes / reader.format.frameBytes).toLong()).toInt()
            for (frame in 0 until count) {
                var sum = 0
                for (channelIndex in 0 until channels) sum += shorts.get(frame * channels + channelIndex)
                mono[frame] = sum / (FULL_SCALE * channels)
            }
            resampler.process(mono, count, sink)
            remaining -= count
        }
        resampler.finish(sink)
    }

    private fun FileChannel.writeFully(buffer: ByteBuffer) {
        while (buffer.hasRemaining()) write(buffer)
    }

    private fun SpeechAudio.isComplete() = file.length() == bytes

    private val SpeechAudio.bytes: Long get() = SpeechAudio.HEADER_BYTES + totalSamples * SpeechAudio.BYTES_PER_SAMPLE

    /** float32 모노 WAV 머리. */
    private fun header(samples: Long): ByteBuffer {
        val dataBytes = samples * SpeechAudio.BYTES_PER_SAMPLE
        val buffer = ByteBuffer.allocate(SpeechAudio.HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt((dataBytes + SpeechAudio.HEADER_BYTES - 8).toInt()).put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray()).putInt(16).putShort(IEEE_FLOAT).putShort(1)
        buffer.putInt(SpeechAudio.SAMPLE_RATE_HZ).putInt(SpeechAudio.SAMPLE_RATE_HZ * SpeechAudio.BYTES_PER_SAMPLE)
        buffer.putShort(SpeechAudio.BYTES_PER_SAMPLE.toShort()).putShort(32)
        buffer.put("data".toByteArray()).putInt(dataBytes.toInt())
        buffer.flip()
        return buffer
    }

    private companion object {
        const val FRAMES_PER_READ = 16_384
        const val FULL_SCALE = 32_768f
        const val IEEE_FLOAT: Short = 3

        /** WAV 의 크기 칸은 32비트다. 16kHz float32 로 약 18.6시간. */
        const val MAX_WAV_BYTES = 0xFFFF_FFFFL
    }
}
