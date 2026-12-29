package app.malgyeol.core.audio.wav

import app.malgyeol.core.audio.PcmFormat
import java.io.EOFException
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 파일이 이 앱이 읽을 수 있는 16비트 PCM WAV 가 아니다. */
class NotPcmWavException(message: String) : IOException(message)

/** 파일 머리에서 읽은 것. [declaredDataBytes] 가 null 이면 아직 마무리되지 않은 녹음이다. */
data class WavInfo(val format: PcmFormat, val dataOffset: Long, val declaredDataBytes: Long?)

/**
 * 이 앱이 쓰는 WAV 머리 80바이트.
 *
 * `fmt ` 앞에 28바이트짜리 `JUNK` 를 비워 둔다. 데이터가 4GB 를 넘으면(48kHz 모노로 약 12.4시간)
 * 그 자리를 `ds64` 로 바꿔 RF64(EBU Tech 3306)로 만든다. 표본을 옮기지 않고 머리만 고치면 된다.
 */
internal object WavHeader {
    const val SIZE = 80
    private const val DS64_SIZE = 28
    private const val FMT_SIZE = 16
    private const val PCM_TAG: Short = 1
    private const val OPEN_SIZE = 0xFFFF_FFFFL
    private const val MAX_RIFF_DATA = OPEN_SIZE - 1 - SIZE

    /** [dataBytes] 가 null 이면 크기를 모르는 「쓰는 중」 머리를 만든다. */
    fun encode(format: PcmFormat, dataBytes: Long?): ByteArray {
        val large = dataBytes != null && dataBytes > MAX_RIFF_DATA
        val riffBytes = dataBytes?.let { it + SIZE - 8 }
        val buffer = ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putTag(if (large) "RF64" else "RIFF")
        buffer.putUInt(if (large || riffBytes == null) OPEN_SIZE else riffBytes)
        buffer.putTag("WAVE")

        buffer.putTag(if (large) "ds64" else "JUNK").putInt(DS64_SIZE)
        if (large) {
            buffer.putLong(riffBytes!!).putLong(dataBytes).putLong(dataBytes / format.frameBytes).putInt(0)
        } else {
            repeat(DS64_SIZE) { buffer.put(0) }
        }

        buffer.putTag("fmt ").putInt(FMT_SIZE)
        buffer.putShort(PCM_TAG).putShort(format.channels.toShort())
        buffer.putInt(format.sampleRateHz).putInt(format.bytesPerSecond)
        buffer.putShort(format.frameBytes.toShort()).putShort(PcmFormat.BITS_PER_SAMPLE.toShort())

        buffer.putTag("data").putUInt(if (large || dataBytes == null) OPEN_SIZE else dataBytes)
        return buffer.array()
    }

    /** 덩어리를 차례로 따라가며 `fmt ` 와 `data` 를 찾는다. */
    fun read(file: RandomAccessFile): WavInfo {
        file.seek(0)
        val riff = file.readBytesLe(12)
        val riffTag = riff.tag()
        if (riffTag != "RIFF" && riffTag != "RF64") throw NotPcmWavException("RIFF 표식이 없다")
        riff.getInt()
        if (riff.tag() != "WAVE") throw NotPcmWavException("WAVE 표식이 없다")

        var format: PcmFormat? = null
        var largeDataBytes: Long? = null
        while (true) {
            val chunk = file.readBytesLe(8)
            val tag = chunk.tag()
            val size = chunk.uInt()
            val body = file.filePointer
            when (tag) {
                "ds64" -> largeDataBytes = file.readBytesLe(16).run { getLong(); getLong() }
                "fmt " -> format = file.readBytesLe(FMT_SIZE).toPcmFormat()
                "data" -> return WavInfo(
                    format = format ?: throw NotPcmWavException("fmt 덩어리가 없다"),
                    dataOffset = body,
                    declaredDataBytes = if (size == OPEN_SIZE) largeDataBytes else size,
                )
            }
            file.seek(body + size + (size and 1))
        }
    }

    private fun ByteBuffer.toPcmFormat(): PcmFormat {
        val tag = getShort()
        val channels = getShort().toInt()
        val rate = getInt()
        getInt()
        getShort()
        val bits = getShort().toInt()
        if (tag != PCM_TAG || bits != PcmFormat.BITS_PER_SAMPLE || channels <= 0 || rate <= 0) {
            throw NotPcmWavException("16비트 PCM 이 아니다: tag=$tag bits=$bits channels=$channels rate=$rate")
        }
        return PcmFormat(rate, channels)
    }

    private fun RandomAccessFile.readBytesLe(count: Int): ByteBuffer {
        val bytes = ByteArray(count)
        try {
            readFully(bytes)
        } catch (e: EOFException) {
            throw NotPcmWavException("머리가 잘렸다").apply { initCause(e) }
        }
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun ByteBuffer.putTag(tag: String) = put(tag.toByteArray(Charsets.US_ASCII))
    private fun ByteBuffer.putUInt(value: Long) = putInt(value.toInt())
    private fun ByteBuffer.uInt(): Long = getInt().toLong() and 0xFFFF_FFFFL
    private fun ByteBuffer.tag(): String = ByteArray(4).also { get(it) }.toString(Charsets.US_ASCII)
}
