package app.malgyeol.core.modelmanager.install

import app.malgyeol.core.common.ROOM_FOR_RECORDING_BYTES
import java.io.IOException
import java.io.RandomAccessFile

/** 모델이 놓이는 저장공간. */
interface ModelSpace {
    /** 앱이 쓸 수 있는 바이트. 시스템이 다른 앱의 캐시를 비워 줄 수 있는 만큼도 든다. */
    fun available(): Long

    /** 파일의 자리를 실제로 잡는다. */
    @Throws(IOException::class)
    fun allocate(file: RandomAccessFile, size: Long)
}

/** [needed] 바이트를 더 놓으려면 비워야 하는 크기. 녹음할 자리는 남긴다. 넉넉하면 0. */
internal fun ModelSpace.shortageFor(needed: Long): Long =
    if (needed <= 0) 0 else (needed + ROOM_FOR_RECORDING_BYTES - available()).coerceAtLeast(0)
