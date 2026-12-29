package app.malgyeol.core.modelmanager.install

import java.io.IOException
import java.io.RandomAccessFile

/** 모델이 놓이는 저장공간. */
interface ModelSpace {
    /** 앱이 쓸 수 있는 바이트. 시스템이 다른 앱의 캐시를 비워 줄 수 있는 만큼도 든다. */
    fun available(): Long

    /** 파일의 자리를 실제로 잡는다. */
    @Throws(IOException::class)
    fun allocate(file: RandomAccessFile, size: Long)

    companion object {
        /** 모델을 받은 뒤에도 녹음할 자리로 남기는 양. 한 시간 반쯤 된다. */
        const val ROOM_FOR_RECORDING = 512L * 1024 * 1024
    }
}
