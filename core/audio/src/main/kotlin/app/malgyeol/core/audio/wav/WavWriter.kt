package app.malgyeol.core.audio.wav

import app.malgyeol.core.audio.PcmFormat
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * 뒤에 붙이기만 하는 WAV 기록기.
 *
 * 표본은 받는 즉시 `write(2)` 로 넘어가므로 프로세스가 강제로 죽어도 남는다. [sync] 는 전원이
 * 끊기는 경우까지 막는다. 머리의 크기 칸은 [finish] 때만 채우고, 그 전에 죽으면 [WavRepair] 가 채운다.
 */
class WavWriter private constructor(
    private val file: RandomAccessFile,
    val format: PcmFormat,
) : Closeable {
    /** 지금까지 온전히 쓴 프레임 수. */
    var frames: Long = 0
        private set

    @Throws(IOException::class)
    fun append(pcm: ByteArray, byteCount: Int) {
        file.write(pcm, 0, byteCount)
        frames += byteCount / format.frameBytes
    }

    @Throws(IOException::class)
    fun sync() = file.channel.force(false)

    /** 머리를 채우고 닫는다. 디스크에 실제로 남은 프레임 수를 돌려준다. */
    @Throws(IOException::class)
    fun finish(): Long = file.use { sealWav(it, format) }

    /** 마무리하지 않고 닫는다. 파일은 「쓰는 중」 상태로 남아 복구 대상이 된다. */
    override fun close() = file.close()

    companion object {
        /** 이미 있는 파일은 덮어쓰지 않는다. */
        @Throws(IOException::class)
        fun create(target: File, format: PcmFormat): WavWriter {
            if (!target.createNewFile()) throw IOException("녹음 파일이 이미 있다")
            val file = RandomAccessFile(target, "rw")
            try {
                file.write(WavHeader.encode(format, dataBytes = null))
                file.channel.force(true)
                target.absoluteFile.parentFile?.let(::syncDirectory)
            } catch (e: IOException) {
                file.close()
                throw e
            }
            return WavWriter(file, format)
        }
    }
}
