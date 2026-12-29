package app.malgyeol.core.audio.wav

import app.malgyeol.core.audio.PcmFormat
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** 되살린 뒤의 파일. [frames] 가 0 이면 표본이 하나도 없었다. */
data class RepairedWav(val format: PcmFormat, val frames: Long)

object WavRepair {
    /**
     * 마무리되지 못한 녹음을 재생할 수 있는 WAV 로 만든다.
     *
     * 길이는 머리가 아니라 디스크에 실제로 있는 바이트 수로 정한다. 표본은 건드리지 않고,
     * 마지막에 반쪽만 써진 프레임이 있으면 그것만 잘라 낸다. 이미 온전한 파일에 다시 불러도 같다.
     *
     * @param expected 머리까지 깨졌을 때 쓸 형식. DB 에 적어 둔 값을 준다.
     */
    @Throws(IOException::class)
    fun repair(target: File, expected: PcmFormat): RepairedWav =
        RandomAccessFile(target, "rw").use { file ->
            val format = try {
                WavHeader.read(file).format
            } catch (_: NotPcmWavException) {
                expected
            }
            RepairedWav(format, sealWav(file, format))
        }
}

/** 파일 길이에 맞춰 머리를 채운다. 정상 종료와 복구가 같은 길을 쓴다. */
internal fun sealWav(file: RandomAccessFile, format: PcmFormat): Long {
    val written = (file.length() - WavHeader.SIZE).coerceAtLeast(0)
    val frames = written / format.frameBytes
    val dataBytes = frames * format.frameBytes
    file.channel.force(false)
    file.setLength(WavHeader.SIZE + dataBytes)
    file.seek(0)
    file.write(WavHeader.encode(format, dataBytes))
    file.channel.force(true)
    return frames
}

/** 새 파일 이름이 디렉터리에 남도록 한다. 디렉터리를 열지 못하는 파일 시스템에서는 건너뛴다. */
internal fun syncDirectory(directory: File) {
    try {
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    } catch (_: IOException) {
        // 표본 자체는 이미 fsync 했다. 이름이 남지 않을 위험은 전원이 바로 끊길 때뿐이다.
    }
}
