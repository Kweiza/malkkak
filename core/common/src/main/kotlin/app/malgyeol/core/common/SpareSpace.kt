package app.malgyeol.core.common

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * 저장공간이 하나도 없을 때 DB 가 쓸 자리.
 *
 * SQLite 는 DB 를 여는 데만도 파일을 새로 만든다. 만들지 못하면 앱이 뜨지 않아, 휴지통을 비워 공간을 만들 길까지 막힌다.
 * 넉넉할 때 파일 하나로 자리를 잡아 두었다가([take]) 모자라면 그 파일을 줄여 내놓는다.
 */
class SpareSpace(private val file: File, private val freeBytes: () -> Long) {
    /** DB 를 열기 전에 부른다. 남은 것의 반만 내놓는다. 여는 사이에 다른 앱이 빈자리를 다 가져가도 휴지통을 비울 자리는 남는다. */
    fun releaseForOpening() {
        shrinkTo(file.length() / 2)
    }

    /** 적지 못했을 때 부른다. 남은 것을 모두 내놓는다. @return 내놓은 것이 있으면 true. 다시 적어 볼 만하다. */
    fun release(): Boolean = shrinkTo(0)

    private fun shrinkTo(bytes: Long): Boolean {
        if (file.length() <= bytes || freeBytes() >= BYTES) return false
        return try {
            FileOutputStream(file, /* append = */ true).channel.use { it.truncate(bytes) }
            true
        } catch (_: IOException) {
            file.delete()
        }
    }

    /** 공간이 넉넉하면 자리를 다시 잡아 둔다. 크기만 늘린 파일은 자리를 차지하지 않으므로 실제로 채운다. */
    fun take() {
        if (file.length() >= BYTES || freeBytes() < ROOMY_BYTES) return
        try {
            file.writeBytes(ByteArray(BYTES.toInt()))
        } catch (_: IOException) {
            file.delete()
        }
    }

    companion object {
        const val BYTES = 4L * 1024 * 1024

        /** 녹음이 멈추는 때(남은 공간 64MB)보다 넉넉할 때만 잡는다. 마지막 공간을 두고 녹음과 다투지 않는다. */
        const val ROOMY_BYTES = 256L * 1024 * 1024
    }
}
