package app.malgyeol.core.modelmanager

import app.malgyeol.core.modelmanager.source.HttpByteSource
import com.google.common.truth.Truth.assertThat
import java.net.HttpURLConnection
import java.net.URL
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Test

class HttpByteSourceTest {
    private val bytes = modelBytes()
    private val server = ModelServer(bytes)

    @After fun tearDown() = server.close()

    private fun source(isSequential: Boolean) =
        HttpByteSource(URL(server.origin.url + "model"), bytes.size.toLong(), isSequential) { it.openConnection() as HttpURLConnection }

    private fun HttpByteSource.bytes(offset: Int, count: Int) = ByteArray(count).also { read(offset.toLong(), it, 0, count) }

    @Test
    fun `이어서 읽으면 한 번만 청한다`() {
        source(isSequential = true).use {
            assertThat(it.bytes(0, 1000)).isEqualTo(bytes.copyOfRange(0, 1000))
            assertThat(it.bytes(1000, 5000)).isEqualTo(bytes.copyOfRange(1000, 6000))
        }
        assertThat(server.rangeStarts).containsExactly(0L)
    }

    @Test
    fun `여기저기 읽을 때는 읽을 만큼만 청한다`() {
        source(isSequential = false).use {
            assertThat(it.bytes(300_000, 1000)).isEqualTo(bytes.copyOfRange(300_000, 301_000))
            assertThat(it.bytes(20, 500)).isEqualTo(bytes.copyOfRange(20, 520))
        }
        assertThat(server.askedBytes.get()).isEqualTo(1500)
    }

    @Test
    fun `읽다가 끊기면 끊긴 자리부터 남은 만큼만 다시 청한다`() {
        server.fault = { index, _ -> if (index == 0) onResponseBody(SocketEffect.CloseSocket()) }
        source(isSequential = false).use {
            assertThat(it.bytes(100, 400_000)).isEqualTo(bytes.copyOfRange(100, 400_100))
        }
        assertThat(server.rangeStarts).hasSize(2)
        assertThat(server.rangeStarts.last()).isGreaterThan(100)
        assertThat(server.askedBytes.get()).isEqualTo(400_000 + (400_100 - server.rangeStarts.last()))
    }
}
