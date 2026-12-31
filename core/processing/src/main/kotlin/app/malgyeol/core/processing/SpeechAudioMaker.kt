package app.malgyeol.core.processing

import android.annotation.SuppressLint
import app.malgyeol.core.audio.capture.StoragePolicy
import app.malgyeol.core.audio.resample.Resampler
import app.malgyeol.core.audio.wav.WavReader
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.SpeechAudio
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import javax.inject.Inject

/**
 * 원본 녹음에서 엔진이 읽을 16kHz 모노 소리를 만든다. 원본은 읽기만 한다.
 *
 * 조금씩 읽고 조금씩 쓴다. 한 시간이면 약 230MB 이고, 다 쓴 뒤에야 [target][make] 이름이 붙으므로
 * 그 이름의 파일이 있으면 온전한 것이다. 같은 원본에서는 늘 같은 파일이 나온다.
 *
 * 뒷부분만 있으면 될 때는 앞을 구멍으로 둔 파일을 만든다. 표본의 자리와 값은 온전한 것과 같고, 구멍은 디스크를 쓰지 않는다.
 * 온전한 것으로 잘못 알지 않게 그 이름은 붙이지 않는다.
 *
 * 쓰는 동안 조금씩 디스크에 내린다. 다 쓰고 한꺼번에 내리면 그때까지 쓴 것이 모두 메모리에 붙들려 뒤에 있는 앱이 밀려난다.
 * 내린 것은 메모리가 모자랄 때 곧바로 비워지고, 남은 것은 엔진이 파일을 열 때 비운다.
 */
class SpeechAudioMaker internal constructor(
    private val settle: (FileChannel) -> Unit = { it.force(false) },
    private val usableBytes: (File) -> Long,
) {
    @SuppressLint("UsableSpace")
    @Inject
    constructor() : this(usableBytes = File::getUsableSpace)

    /**
     * @param from 엔진이 읽기 시작할 자리(16kHz 표본). 그 앞은 비어 있을 수 있다.
     * @param maxSeconds 앞에서 이만큼만 쓴다.
     * @param checkActive 조각마다 불린다. 취소됐으면 예외를 던진다.
     */
    fun make(
        source: File,
        target: File,
        from: Long = 0,
        maxSeconds: Int = Int.MAX_VALUE,
        checkActive: () -> Unit = {},
    ): SpeechAudio = read(source) { reader ->
        val frames = minOf(reader.frames, maxSeconds.toLong() * reader.format.sampleRateHz)
        val whole = speech(target, resampler(reader).outputFrames(frames))
        when {
            whole.isComplete() -> whole
            from > 0 -> whole.copy(file = tailOf(target)).also { write(reader, frames, it, from, checkActive) }
            else -> whole.also {
                discard(target)
                write(reader, frames, it.copy(file = partOf(target)), from, checkActive)
                if (!partOf(target).renameTo(target)) throw IOException("이름을 바꾸지 못했다")
            }
        }
    }

    /**
     * 쓰는 중인 [source] 에서 [from] 부터 [until] 앞까지. 녹음이 끝난 뒤에 만든 것의 같은 자리와 비트까지 같다.
     *
     * [settledSamples] 를 넘는 [until] 은 아직 만들 수 없다. 녹음이 쓸 공간을 먹지 않게, 모자란다고 알릴 만큼 남으면 만들지 않는다.
     */
    fun makeSoFar(source: File, target: File, from: Long, until: Long, checkActive: () -> Unit = {}): SpeechAudio = read(source) { reader ->
        check(until <= resampler(reader).settledFrames(reader.frames)) { "$until 까지는 아직 정해지지 않았다" }
        speech(target, until).copy(file = tailOf(target), isGrowing = true).also {
            write(reader, reader.frames, it, from, checkActive, keptFree = StoragePolicy(reader.format).lowBytes)
        }
    }

    /** 쓰는 중인 [source] 에서 뒤에 무엇이 오든 바뀌지 않는 16kHz 표본의 수. 전원이 끊겨도 남을 것만 센다. */
    fun settledSamples(source: File): Long = read(source) { reader ->
        reader.sync()
        resampler(reader).settledFrames(reader.frames)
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

    /** [make] 로 처음부터 끝까지 만들려면 더 비워야 할 크기. 남은 공간을 재지 못하면 하나도 없는 것으로 본다. */
    fun shortBytes(source: File, target: File): Long =
        plan(source, target).let { if (it.isComplete()) 0 else shortBytes(it.bytes, partOf(target)) }

    /** 쓰다 만 것이 차지한 자리는 쓰기 전에 돌려받으므로 남은 것으로 센다. */
    private fun shortBytes(needed: Long, partial: File, keptFree: Long = StoragePolicy.RESERVE_BYTES): Long {
        val directory = checkNotNull(partial.absoluteFile.parentFile)
        return (needed - partial.length() + keptFree - usableBytes(directory)).coerceAtLeast(0)
    }

    private fun <T> read(source: File, use: (WavReader) -> T): T = try {
        WavReader(source).use(use)
    } catch (e: IOException) {
        throw EngineException(EngineFailure.AUDIO_UNREADABLE, e.javaClass.simpleName, e)
    }

    private fun resampler(reader: WavReader) = Resampler(reader.format.sampleRateHz, SpeechAudio.SAMPLE_RATE_HZ)

    /** 여기서 만든 것과 만들다 만 것을 지운다. */
    fun discard(target: File) = listOf(target, partOf(target), tailOf(target)).forEach(File::delete)

    private fun partOf(target: File) = File(target.path + ".part")

    /** 앞이 구멍인 것. 크기로는 온전한 것과 가를 수 없고, 디스크에서 차지한 자리도 크기보다 작다. */
    private fun tailOf(target: File) = File(target.path + ".tail")

    /**
     * [audio] 의 파일에 머리와 [from] 부터의 표본을 쓴다. 원본은 [frames] 까지만 본다. 다 쓰지 못하면 남기지 않는다.
     *
     * @param keptFree 다 쓴 뒤에도 비어 있어야 할 크기.
     */
    private fun write(
        reader: WavReader,
        frames: Long,
        audio: SpeechAudio,
        from: Long,
        checkActive: () -> Unit,
        keptFree: Long = StoragePolicy.RESERVE_BYTES,
    ) {
        audio.file.delete() // 앞서 쓰다 만 것이 차지한 자리부터 돌려받는다.
        val needed = audio.bytes - from * SpeechAudio.BYTES_PER_SAMPLE
        if (shortBytes(needed, audio.file, keptFree) > 0) throw EngineException(EngineFailure.STORAGE_FULL, "$needed 바이트가 필요하다")
        var isWritten = false
        try {
            RandomAccessFile(audio.file, "rw").use { file ->
                file.setLength(audio.bytes)
                val channel = file.channel
                channel.writeFully(header(audio.totalSamples))
                channel.position(SpeechAudio.HEADER_BYTES + from * SpeechAudio.BYTES_PER_SAMPLE)
                convert(reader, frames, from until audio.totalSamples, channel, checkActive)
                channel.force(true)
            }
            isWritten = true
        } finally {
            if (!isWritten) audio.file.delete()
        }
    }

    /** 16kHz 표본 가운데 [wanted] 만 [channel] 에 이어 쓴다. 원본은 거기에 드는 데부터 읽는다. */
    private fun convert(reader: WavReader, frames: Long, wanted: LongRange, channel: FileChannel, checkActive: () -> Unit) {
        val channels = reader.format.channels
        val pcm = ByteArray(FRAMES_PER_READ * reader.format.frameBytes)
        val shorts = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val mono = FloatArray(FRAMES_PER_READ)
        var out = ByteBuffer.allocate(0)
        val resampler = resampler(reader)
        val start = resampler.startFor(wanted.first)
        var skipped = start.skippedOutputs
        var missing = wanted.last + 1 - wanted.first
        var unsettled = 0
        val sink = { samples: FloatArray, count: Int ->
            val first = minOf(skipped, count.toLong()).toInt()
            val taken = minOf(missing, (count - first).toLong()).toInt()
            skipped -= first
            missing -= taken
            val bytes = taken * SpeechAudio.BYTES_PER_SAMPLE
            if (out.capacity() < bytes) out = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)
            out.clear().limit(bytes)
            out.asFloatBuffer().put(samples, first, taken)
            channel.writeFully(out)
            unsettled += bytes
            if (unsettled >= BYTES_PER_SETTLE) {
                settle(channel)
                unsettled = 0
            }
        }
        reader.seek(start.inputFrame)
        var remaining = frames - start.inputFrame
        while (remaining > 0 && missing > 0) {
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
        if (missing > 0) resampler.finish(sink)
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
        const val BYTES_PER_SETTLE = 8 shl 20
        const val FULL_SCALE = 32_768f
        const val IEEE_FLOAT: Short = 3

        /** WAV 의 크기 칸은 32비트다. 16kHz float32 로 약 18.6시간. */
        const val MAX_WAV_BYTES = 0xFFFF_FFFFL
    }
}
