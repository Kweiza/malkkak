package app.malgyeol.core.audio.capture

import app.malgyeol.core.audio.PcmFormat
import java.io.Closeable
import java.io.IOException

/** 마이크를 열지 못했거나 녹음 도중에 잃었다. */
class PcmSourceException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** 표본을 내주는 쪽. 실제 기기에서는 [AudioRecordSource], 시험에서는 가짜가 이 자리에 온다. */
interface PcmSource : Closeable {
    val format: PcmFormat

    /** 표본을 읽을 스레드에서 한 번 불린다. 우선순위를 올리는 자리다. */
    fun prepareReadThread() {}

    @Throws(PcmSourceException::class)
    fun start()

    /** [buffer] 가 찰 때까지 기다린다. 돌려주는 값은 채운 바이트 수. */
    @Throws(PcmSourceException::class)
    fun read(buffer: ByteArray): Int

    /** 다른 스레드에서 불러도 된다. 기다리던 [read] 를 풀어 준다. */
    fun stop()
}
