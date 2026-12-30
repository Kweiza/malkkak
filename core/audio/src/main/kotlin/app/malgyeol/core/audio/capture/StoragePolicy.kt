package app.malgyeol.core.audio.capture

import android.annotation.SuppressLint
import app.malgyeol.core.audio.PcmFormat
import java.io.File

/** 남은 공간을 재는 자리. 시험에서는 가짜로 바꾼다. */
fun interface StorageProbe {
    fun availableBytes(): Long
}

/**
 * 녹음이 놓이는 볼륨의 남은 공간.
 *
 * 캐시를 지워 더 얻을 수 있는 공간은 세지 않는다. 그 공간은 따로 청해야 생기고, 쓰는 도중에는 믿을 수 없다.
 */
@SuppressLint("UsableSpace")
class VolumeStorageProbe(private val directory: File) : StorageProbe {
    override fun availableBytes(): Long = directory.usableSpace
}

/**
 * 저장공간 규칙.
 *
 * [RESERVE_BYTES] 는 끝까지 쓰지 않고 남긴다. 머리를 채우고 DB 에 결과를 적을 자리가 있어야
 * 이미 받은 녹음이 온전히 남기 때문이다.
 */
class StoragePolicy(private val format: PcmFormat) {
    fun remainingMillis(availableBytes: Long): Long =
        (availableBytes - RESERVE_BYTES).coerceAtLeast(0) * 1000 / format.bytesPerSecond

    fun canStart(availableBytes: Long): Boolean = remainingMillis(availableBytes) >= MIN_START_MILLIS

    fun mustStop(availableBytes: Long): Boolean = remainingMillis(availableBytes) == 0L

    fun isLow(availableBytes: Long): Boolean = remainingMillis(availableBytes) < LOW_MILLIS

    /** 이보다 적게 남으면 [isLow] 다. */
    val lowBytes: Long get() = RESERVE_BYTES + LOW_MILLIS * format.bytesPerSecond / 1000

    companion object {
        const val RESERVE_BYTES = 64L * 1024 * 1024
        const val MIN_START_MILLIS = 60_000L
        const val LOW_MILLIS = 10 * 60_000L
    }
}
