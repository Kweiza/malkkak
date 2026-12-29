package app.malgyeol.core.modelmanager.source

import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** 모델의 바이트가 오는 곳. 네트워크든 고른 파일이든 설치하는 쪽은 이것만 안다. */
internal interface ByteSource : Closeable {
    val size: Long

    /** 네트워크처럼 다시 읽으면 결과가 달라질 수 있는가. */
    val isRemote: Boolean

    /**
     * [offset] 부터 [count] 바이트를 [into] 의 [at] 자리에 채운다. 다 채우지 못하면 예외를 던진다.
     *
     * 부른 스레드에서 기다린다. 다른 스레드가 [close] 를 부르면 곧 예외로 끝난다.
     * @param onBytes 받는 대로 불린다. 여기서 예외를 던지면 그만 읽는다
     */
    @Throws(IOException::class)
    fun read(offset: Long, into: ByteArray, at: Int, count: Int, onBytes: (Int) -> Unit = {})
}

/** 휴대폰 안의 파일. */
internal class FileByteSource(private val channel: FileChannel, override val size: Long = channel.size()) : ByteSource {
    override val isRemote get() = false

    override fun read(offset: Long, into: ByteArray, at: Int, count: Int, onBytes: (Int) -> Unit) {
        var done = 0
        while (done < count) {
            val step = minOf(count - done, STEP)
            val read = channel.read(ByteBuffer.wrap(into, at + done, step), offset + done)
            if (read < 0) throw EOFException("파일이 ${offset + done} 바이트에서 끝났다")
            done += read
            onBytes(read)
        }
    }

    override fun close() = channel.close()

    private companion object {
        const val STEP = 1 shl 20
    }
}
