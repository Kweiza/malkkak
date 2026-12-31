package app.malgyeol.core.importer.decode

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import app.malgyeol.core.importer.ImportException
import app.malgyeol.core.importer.ImportProblem
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import javax.inject.Inject

/** 시스템의 MediaExtractor 와 MediaCodec 으로 푼다. 무엇을 풀 수 있는지는 기기가 정한다. */
internal class MediaAudioDecoder @Inject constructor() : AudioDecoder {
    override fun decode(source: FileDescriptor, audio: DecodedAudio, checkpoint: () -> Unit): DecodeEnd {
        val extractor = MediaExtractor()
        try {
            val format = extractor.open(source)
            audio.begin(format.declaredLength())
            format.dropImpossiblePadding()
            // WAV 처럼 이미 풀려 있는 소리는 해독기를 거치지 않는다.
            if (format.mime == MediaFormat.MIMETYPE_AUDIO_RAW) return copyRaw(extractor, format, audio, checkpoint)
            val fed = FedBytes(isAdts = format.getInteger(MediaFormat.KEY_IS_ADTS, 0) == 1)
            val end = decodeWithCodec(extractor, format, audio, fed, checkpoint)
            // 추출기는 읽다 막혀도 파일이 끝났다고만 한다. 길이가 적혀 있지 않은 형식은 읽은 양으로 가린다.
            return if (elementaryBytes(source)?.let(fed::isShortOf) == true) DecodeEnd.BROKEN else end
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // 깨진 파일에서 추출기와 해독기가 무엇을 던지는지는 문서에 없고 기기마다 다르다. 파일 하나 때문에
            // 앱이 죽으면 줄에 있던 다른 파일까지 잃는다.
            throw ImportException(ImportProblem.UNREADABLE, e)
        } finally {
            extractor.release()
        }
    }

    /** 첫 번째 소리 트랙을 고른다. */
    private fun MediaExtractor.open(source: FileDescriptor): MediaFormat {
        val formats = try {
            setDataSource(source)
            (0 until trackCount).map(::getTrackFormat)
        } catch (e: Exception) {
            // 모르는 파일이면 IOException 이고, 머리가 깨졌으면 여러 RuntimeException 이 온다.
            throw ImportException(ImportProblem.UNREADABLE, e)
        }
        val track = formats.indexOfFirst { it.mime.startsWith("audio/") }
        if (track < 0) throw ImportException(if (formats.isEmpty()) ImportProblem.UNREADABLE else ImportProblem.NO_AUDIO)
        selectTrack(track)
        return formats[track]
    }

    private fun copyRaw(
        extractor: MediaExtractor,
        format: MediaFormat,
        audio: DecodedAudio,
        checkpoint: () -> Unit,
    ): DecodeEnd {
        audio.format(format.toPcmLayout())
        var buffer = ByteBuffer.allocateDirect(0)
        while (true) {
            checkpoint()
            val size = extractor.sampleSize.toInt()
            if (size < 0) return DecodeEnd.COMPLETE
            if (buffer.capacity() < size) buffer = sampleBuffer(size)
            buffer.clear()
            val read = extractor.readSampleData(buffer, 0)
            if (read < 0) return DecodeEnd.COMPLETE
            buffer.position(0).limit(read)
            audio.pcm(buffer.order(ByteOrder.LITTLE_ENDIAN), extractor.sampleTime)
            extractor.advance()
        }
    }

    private fun decodeWithCodec(
        extractor: MediaExtractor,
        format: MediaFormat,
        audio: DecodedAudio,
        fed: FedBytes,
        checkpoint: () -> Unit,
    ): DecodeEnd {
        // 해독기가 적어 둔 비트율의 한도는 믿을 것이 못 된다. G.711 은 채널이 몇이든 64kbps 라고 적혀 있다.
        val wanted = MediaFormat(format).apply { removeKey(MediaFormat.KEY_BIT_RATE) }
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(wanted)
            ?: throw ImportException(ImportProblem.UNSUPPORTED)
        val codec = try {
            MediaCodec.createByCodecName(name)
        } catch (e: IOException) {
            throw ImportException(ImportProblem.UNSUPPORTED, e)
        }
        try {
            try {
                codec.configure(format, null, null, 0)
                codec.start()
            } catch (e: IllegalArgumentException) {
                throw ImportException(ImportProblem.UNSUPPORTED, e)
            } catch (e: IllegalStateException) {
                throw ImportException(ImportProblem.UNSUPPORTED, e)
            }
            return pump(CodecInput(extractor, codec, format, fed), CodecOutput(codec, audio), checkpoint)
        } finally {
            codec.release()
        }
    }

    private fun pump(input: CodecInput, output: CodecOutput, checkpoint: () -> Unit): DecodeEnd {
        var stuckNanos = 0L
        while (!output.isDone) {
            checkpoint()
            val began = System.nanoTime() // 위에서 쉰 시간은 해독기가 멈춘 시간이 아니다.
            val hasMoved = try {
                val hasFed = input.feed()
                // 넣은 것이 있으면 기다리지 않고 바로 다음 것을 넣는다.
                output.take(if (hasFed) 0 else WAIT_MICROS) || hasFed
            } catch (e: CancellationException) {
                throw e // IllegalStateException 의 하위 클래스다. 그만둔 것을 깨진 파일로 여기지 않는다.
            } catch (_: IllegalStateException) {
                return DecodeEnd.BROKEN // MediaCodec.CodecException 도 여기 든다.
            }
            stuckNanos = if (hasMoved) 0 else stuckNanos + (System.nanoTime() - began)
            if (stuckNanos > STUCK_NANOS) return DecodeEnd.BROKEN
        }
        return DecodeEnd.COMPLETE
    }

    /** 파일의 조각을 차례로 해독기에 넣는다. */
    private class CodecInput(
        private val extractor: MediaExtractor,
        private val codec: MediaCodec,
        format: MediaFormat,
        private val fed: FedBytes,
    ) {
        /** 아무 데서나 끊어도 되는 형식이면 한 순간의 바이트 수. G.711 은 채널마다 한 바이트다. */
        private val frameBytes = if (format.mime in G711) format.positive(MediaFormat.KEY_CHANNEL_COUNT) else null
        private val sampleRate = format.positive(MediaFormat.KEY_SAMPLE_RATE)

        /** 해독기의 버퍼보다 커서 나눠 넣는 중인 조각. */
        private var rest = ByteBuffer.allocate(0)
        private var restMicros = 0L
        private var isDone = false

        /** 넣은 것이 있었으면 true. */
        fun feed(): Boolean {
            if (isDone) return false
            val index = codec.dequeueInputBuffer(0)
            if (index < 0) return false
            val buffer = checkNotNull(codec.getInputBuffer(index))
            if (rest.hasRemaining()) {
                feedRest(index, buffer)
                return true
            }
            val size = extractor.sampleSize
            if (size >= 0) fed.add(size)
            when {
                size < 0 -> {
                    codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    isDone = true
                }
                size <= buffer.capacity() -> {
                    val read = extractor.readSampleData(buffer, 0).coerceAtLeast(0)
                    codec.queueInputBuffer(index, 0, read, extractor.sampleTime, 0)
                    extractor.advance()
                }
                else -> {
                    checkNotNull(frameBytes) { "해독기의 버퍼보다 큰 조각" }
                    rest = sampleBuffer(size.toInt())
                    rest.limit(extractor.readSampleData(rest, 0).coerceAtLeast(0))
                    restMicros = extractor.sampleTime
                    extractor.advance()
                    feedRest(index, buffer)
                }
            }
            return true
        }

        private fun feedRest(index: Int, buffer: ByteBuffer) {
            val frames = minOf(rest.remaining(), buffer.capacity()) / checkNotNull(frameBytes)
            val end = rest.limit()
            val size = if (frames == 0) rest.remaining() else frames * frameBytes
            buffer.clear()
            rest.limit(rest.position() + size)
            buffer.put(rest)
            rest.limit(end)
            codec.queueInputBuffer(index, 0, size, restMicros, 0)
            restMicros += frames * 1_000_000L / sampleRate
        }
    }

    private class CodecOutput(private val codec: MediaCodec, private val audio: DecodedAudio) {
        private val info = MediaCodec.BufferInfo()
        var isDone = false
            private set

        /** 나온 것이 있었으면 true. */
        fun take(waitMicros: Long): Boolean {
            val index = codec.dequeueOutputBuffer(info, waitMicros)
            // 여기서 비로소 진짜 표본율을 안다. HE-AAC 는 파일에 절반으로 적혀 있기도 하다.
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) audio.format(codec.outputFormat.toPcmLayout())
            if (index < 0) return index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
            if (info.size > 0) {
                val bytes = checkNotNull(codec.getOutputBuffer(index))
                bytes.position(info.offset).limit(info.offset + info.size)
                audio.pcm(bytes.slice().order(ByteOrder.LITTLE_ENDIAN), info.presentationTimeUs)
            }
            codec.releaseOutputBuffer(index, false)
            isDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            return true
        }
    }

    private companion object {
        val G711 = setOf(MediaFormat.MIMETYPE_AUDIO_G711_ALAW, MediaFormat.MIMETYPE_AUDIO_G711_MLAW)
        const val WAIT_MICROS = 10_000L

        /** 깨진 파일을 받은 해독기가 끝났다는 말도 없이 멈추는 일이 있다. */
        const val STUCK_NANOS = 60_000_000_000L
    }
}

private val MediaFormat.mime: String get() = getString(MediaFormat.KEY_MIME).orEmpty()

/** 깨진 머리에는 꼭 있어야 할 숫자가 없거나 0 이기도 하다. */
private fun MediaFormat.positive(key: String): Int =
    getInteger(key, 0).takeIf { it > 0 } ?: throw ImportException(ImportProblem.UNREADABLE, IOException("$key 가 없다"))

private fun MediaFormat.declaredLength(): DeclaredLength? {
    val micros = getLong(MediaFormat.KEY_DURATION, 0).takeIf { it > 0 } ?: return null
    return DeclaredLength(micros, mime == MediaFormat.MIMETYPE_AUDIO_MPEG || getInteger(MediaFormat.KEY_IS_ADTS, 0) == 1)
}

/**
 * 끝에 덧붙은 무음의 길이는 추출기가 파일에 적힌 길이들로 셈한다. 길이가 틀린 파일에서는 이 값이 터무니없이 커지고,
 * 해독기는 그만큼을 쥐고 있다가 늦게 내놓아 소리가 통째로 밀린다.
 */
private fun MediaFormat.dropImpossiblePadding() {
    if (getInteger(MediaFormat.KEY_ENCODER_PADDING, 0) !in 0..MAX_PADDING) removeKey(MediaFormat.KEY_ENCODER_PADDING)
}

/** 덧붙은 무음은 조각 하나보다 짧다. 가장 긴 조각은 HE-AAC 의 2048 표본이고, MP3 는 이 값을 12비트로 적는다. */
private const val MAX_PADDING = 4096

/** 조각 하나는 길어야 몇백 KB 다. 깨진 파일이 말하는 크기만큼 메모리를 잡지 않는다. */
private fun sampleBuffer(size: Int): ByteBuffer {
    if (size > MAX_SAMPLE_BYTES) throw ImportException(ImportProblem.UNREADABLE, IOException("조각이 $size 바이트"))
    return ByteBuffer.allocateDirect(size)
}

private const val MAX_SAMPLE_BYTES = 16 * 1024 * 1024

private fun MediaFormat.toPcmLayout() = PcmLayout(
    sampleRateHz = positive(MediaFormat.KEY_SAMPLE_RATE),
    channels = positive(MediaFormat.KEY_CHANNEL_COUNT),
    channelMask = getInteger(MediaFormat.KEY_CHANNEL_MASK, 0),
    encoding = when (val encoding = getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)) {
        AudioFormat.ENCODING_PCM_8BIT -> PcmEncoding.U8
        AudioFormat.ENCODING_PCM_16BIT -> PcmEncoding.S16
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> PcmEncoding.S24
        AudioFormat.ENCODING_PCM_32BIT -> PcmEncoding.S32
        AudioFormat.ENCODING_PCM_FLOAT -> PcmEncoding.FLOAT
        else -> throw ImportException(ImportProblem.UNSUPPORTED, IOException("PCM 형식 $encoding"))
    },
)
