package app.malgyeol.core.audio.wav

import app.malgyeol.core.audio.PcmFormat
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** 전체를 메모리에 올리지 않고 표본을 차례로 읽는다. 쓰는 중인 파일도 읽는다. 그때 [frames] 는 연 순간까지 적힌 것이다. */
class WavReader @Throws(IOException::class) constructor(source: File) : Closeable {
    private val file = RandomAccessFile(source, "r")
    val format: PcmFormat
    val frames: Long
    private val dataOffset: Long
    private var remainingBytes: Long

    init {
        try {
            val info = WavHeader.read(file)
            val present = file.length() - info.dataOffset
            val dataBytes = minOf(present, info.declaredDataBytes ?: present)
            format = info.format
            dataOffset = info.dataOffset
            frames = dataBytes / format.frameBytes
            remainingBytes = frames * format.frameBytes
            file.seek(dataOffset)
        } catch (e: IOException) {
            file.close()
            throw e
        }
    }

    /** 다음에 [frame] 번부터 읽는다. */
    @Throws(IOException::class)
    fun seek(frame: Long) {
        require(frame in 0..frames) { "$frame 은 0..$frames 밖이다" }
        file.seek(dataOffset + frame * format.frameBytes)
        remainingBytes = (frames - frame) * format.frameBytes
    }

    /** [frames] 까지는 전원이 끊겨도 남게 한다. 다른 곳에서 쓰는 중인 파일일 때 부른다. */
    @Throws(IOException::class)
    fun sync() = file.channel.force(false)

    /** 채운 바이트 수. 끝이면 -1. 늘 프레임 단위로 돌려준다. */
    @Throws(IOException::class)
    fun read(buffer: ByteArray): Int {
        if (remainingBytes == 0L) return -1
        val wanted = minOf(remainingBytes, (buffer.size - buffer.size % format.frameBytes).toLong()).toInt()
        file.readFully(buffer, 0, wanted)
        remainingBytes -= wanted
        return wanted
    }

    override fun close() = file.close()
}
