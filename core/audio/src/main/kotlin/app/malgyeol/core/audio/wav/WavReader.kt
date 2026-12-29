package app.malgyeol.core.audio.wav

import app.malgyeol.core.audio.PcmFormat
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** 전체를 메모리에 올리지 않고 표본을 차례로 읽는다. */
class WavReader @Throws(IOException::class) constructor(source: File) : Closeable {
    private val file = RandomAccessFile(source, "r")
    val format: PcmFormat
    val frames: Long
    private var remainingBytes: Long

    init {
        try {
            val info = WavHeader.read(file)
            val present = file.length() - info.dataOffset
            val dataBytes = minOf(present, info.declaredDataBytes ?: present)
            format = info.format
            frames = dataBytes / format.frameBytes
            remainingBytes = frames * format.frameBytes
            file.seek(info.dataOffset)
        } catch (e: IOException) {
            file.close()
            throw e
        }
    }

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
