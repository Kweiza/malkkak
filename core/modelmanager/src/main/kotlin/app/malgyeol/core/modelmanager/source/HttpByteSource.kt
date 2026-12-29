package app.malgyeol.core.modelmanager.source

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** 서버가 거절했다. 같은 요청을 되풀이해도 나아지지 않는다. */
internal class ServerRefusedException(val code: Int) : IOException("서버가 $code 로 답했다")

/** 서버의 파일이 고정한 파일과 다르다. */
internal class ServerMismatchException(message: String) : IOException(message)

/**
 * 공개 모델 저장소의 파일 하나.
 *
 * @param isSequential 앞에서 뒤로 죽 읽을 때 true. 응답 하나를 끝까지 이어 쓴다. false 면 읽을 만큼만 청한다.
 *   여기저기 읽으면서 끝까지 청하면, 버리는 응답에 이미 실려 온 바이트만큼 데이터를 헛쓴다
 * @param open 어느 네트워크로 나갈지는 부르는 쪽이 정한다. Wi-Fi 만 쓰기로 했으면 그 연결로만 나간다
 */
internal class HttpByteSource(
    private val url: URL,
    override val size: Long,
    private val isSequential: Boolean = true,
    private val timeoutMillis: Int = 20_000,
    private val open: (URL) -> HttpURLConnection,
) : ByteSource {
    private class Response(val body: InputStream, var position: Long, val end: Long)

    private var response: Response? = null

    /** 연결하는 중인 것도 다른 스레드가 끊을 수 있게 열자마자 적어 둔다. */
    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var isClosed = false

    override val isRemote get() = true

    override fun read(offset: Long, into: ByteArray, at: Int, count: Int, onBytes: (Int) -> Unit) {
        var done = 0
        while (done < count) {
            val before = done
            try {
                val response = responseAt(offset + done, until = offset + count)
                while (done < count) {
                    val read = response.body.read(into, at + done, minOf(count - done, STEP))
                    if (read < 0) throw EOFException("응답이 ${response.position} 바이트에서 끊겼다")
                    response.position += read
                    done += read
                    onBytes(read)
                }
                if (response.position == response.end) finish(response)
            } catch (e: Throwable) {
                // 어디까지 왔는지 모르는 응답은 다시 쓰지 않는다.
                disconnect()
                // 조금이라도 받고 끊겼으면 받은 자리부터 잇는다. 자주 끊기는 연결에서도 한 블록을 채울 수 있다.
                if (e !is IOException || isClosed || done == before) throw e
            }
        }
    }

    private fun responseAt(offset: Long, until: Long): Response {
        response?.let {
            if (it.position == offset) return it
            disconnect()
        }
        return request(offset, if (isSequential) size else until).also { response = it }
    }

    /** 다 읽은 응답을 닫는다. 끊지 않으므로 다음 요청이 같은 연결을 다시 쓴다. */
    private fun finish(finished: Response) {
        finished.body.close()
        response = null
        connection = null
    }

    private fun request(offset: Long, end: Long): Response {
        val connection = open(url)
        this.connection = connection
        if (isClosed) throw IOException("닫힌 뒤에 읽으려고 했다")
        connection.connectTimeout = timeoutMillis
        connection.readTimeout = timeoutMillis
        connection.useCaches = false
        // 기본값은 기기 이름과 OS 판을 담는다. 서버에 알릴 까닭이 없다.
        connection.setRequestProperty("User-Agent", "malgyeol")
        // 압축되면 자리를 셀 수 없다.
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setRequestProperty("Range", "bytes=$offset-${end - 1}")
        val total = when (val code = connection.responseCode) {
            HttpURLConnection.HTTP_PARTIAL -> connection.rangeTotal(offset)
            // 구간을 못 고르는 서버라도 처음부터 읽을 때는 쓸 수 있다.
            HttpURLConnection.HTTP_OK -> if (offset == 0L) connection.contentLengthLong else throw ServerRefusedException(code)
            RANGE_NOT_SATISFIABLE -> throw ServerMismatchException("서버의 파일이 $offset 바이트보다 짧다")
            HttpURLConnection.HTTP_CLIENT_TIMEOUT, TOO_MANY_REQUESTS -> throw IOException("서버가 $code 로 답했다")
            in 400..499 -> throw ServerRefusedException(code)
            else -> throw IOException("서버가 $code 로 답했다")
        }
        if (total != size) throw ServerMismatchException("서버의 파일은 $total 바이트이고 고정한 파일은 $size 바이트다")
        return Response(connection.inputStream, offset, end)
    }

    /** `bytes 0-15/4343263616` 에서 전체 크기. */
    private fun HttpURLConnection.rangeTotal(offset: Long): Long {
        val match = getHeaderField("Content-Range")?.let(CONTENT_RANGE::matchEntire)
            ?: throw ServerMismatchException("Content-Range 를 읽을 수 없다")
        val (start, total) = match.destructured
        if (start.toLong() != offset) throw ServerMismatchException("$offset 을 청했는데 $start 부터 왔다")
        return total.toLong()
    }

    private fun disconnect() {
        response = null
        connection?.disconnect()
        connection = null
    }

    override fun close() {
        isClosed = true
        connection?.disconnect()
    }

    private companion object {
        const val STEP = 64 * 1024
        const val RANGE_NOT_SATISFIABLE = 416
        const val TOO_MANY_REQUESTS = 429
        val CONTENT_RANGE = Regex("""bytes (\d+)-\d+/(\d+)""")
    }
}
