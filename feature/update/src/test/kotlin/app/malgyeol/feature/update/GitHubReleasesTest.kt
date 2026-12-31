package app.malgyeol.feature.update

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Before
import org.junit.Test

/** 로컬 시험 서버에 묻는다. */
class GitHubReleasesTest {
    private val server = MockWebServer()

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.close()

    private fun ask(limit: Duration = 10.seconds): AppVersion? = runBlocking {
        GitHubReleases(ReleaseOrigin(server.url("/repos/someone/app/releases/latest").toString()), Dispatchers.IO, limit).latest()
    }

    private fun answer(body: String, code: Int = 200, change: MockResponse.Builder.() -> Unit = {}) =
        server.enqueue(MockResponse.Builder().code(code).body(body).apply(change).build())

    /** GitHub 의 답에서 추린 꼴. 앱은 이름 하나만 읽는다. */
    private fun release(tag: String, notes: String = "고친 것") =
        """{"url":"https://api.github.com/x","html_url":"https://example.com/","id":7,"author":{"login":"a","site_admin":false},""" +
            """"tag_name":"$tag","draft":false,"prerelease":false,"assets":[{"name":"app.apk","size":1}],"body":"$notes"}"""

    @Test
    fun `가장 새 배포본의 버전을 읽는다`() {
        answer(release("v1.10.0"))
        assertThat(ask().toString()).isEqualTo("1.10.0")
    }

    @Test
    fun `요청에는 주소와 앱 이름만 있다`() {
        answer(release("v1.2.0"))
        ask()
        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("GET")
        assertThat(request.target).isEqualTo("/repos/someone/app/releases/latest")
        assertThat(request.body?.size ?: 0).isEqualTo(0)
        assertThat(request.headers.toMap()).containsExactly(
            "User-Agent", "malkkak",
            "Accept", "application/vnd.github+json",
            "Accept-Encoding", "identity",
            "Host", "${server.hostName}:${server.port}",
            "Connection", "keep-alive",
            // useCaches 를 끄면 PC 의 HttpURLConnection 이 붙인다.
            "Cache-Control", "no-cache", "Pragma", "no-cache",
        )
    }

    @Test
    fun `거절하면 모르는 것으로 친다`() {
        for (code in listOf(204, 304, 401, 403, 404, 429, 500, 503)) {
            answer(if (code in setOf(204, 304)) "" else release("v9.0.0"), code)
            assertWithMessage("$code").that(ask()).isNull()
        }
    }

    @Test
    fun `깨진 답과 처음 보는 꼴은 모르는 것으로 친다`() {
        val strange = listOf(
            "", "안녕", "<html>로그인하세요</html>", "null", "[]", "7", "{", "{}", """{"tag_name":null}""", """{"tag_name":{"a":1}}""",
            """{"tag_name":["v1.2.0"]}""", release("latest"), release("v1.2.0-rc1"), release("v1.2.0").dropLast(40),
        )
        for (body in strange) {
            answer(body)
            assertWithMessage(body).that(ask()).isNull()
        }
    }

    @Test
    fun `너무 긴 답은 끝까지 받지 않는다`() {
        val short = release("v1.2.0", "")
        val room = GitHubReleases.MAX_BYTES - short.length
        answer(release("v1.2.0", "a".repeat(room)))
        assertThat(ask().toString()).isEqualTo("1.2.0")
        answer(release("v1.2.0", "a".repeat(room + 1)))
        assertThat(ask()).isNull()
    }

    @Test
    fun `도중에 끊기거나 아예 닿지 않으면 모르는 것으로 친다`() {
        answer(release("v1.2.0")) { onResponseBody(SocketEffect.CloseSocket()) }
        assertThat(ask()).isNull()
        answer(release("v1.2.0")) { onResponseStart(SocketEffect.CloseSocket()) }
        answer(release("v1.2.0")) { onResponseStart(SocketEffect.CloseSocket()) }
        assertThat(ask()).isNull()
        server.close()
        assertThat(ask()).isNull()
    }

    @Test
    fun `답이 없거나 조금씩 흘려 보내도 한도를 넘겨 붙잡고 있지 않는다`() {
        answer(release("v1.2.0")) { headersDelay(30, TimeUnit.SECONDS) }
        val (silent, silentTime) = measureTimedValue { ask(500.milliseconds) }
        assertThat(silent).isNull()
        assertThat(silentTime).isLessThan(10.seconds)

        // 바이트가 끊이지 않아 읽기의 한도에는 걸리지 않는다. 다 보내는 데 1분이 넘는다.
        answer(release("v1.2.0", "a".repeat(700))) { throttleBody(1, 100, TimeUnit.MILLISECONDS) }
        val (dripped, drippedTime) = measureTimedValue { ask(500.milliseconds) }
        assertThat(dripped).isNull()
        assertThat(drippedTime).isLessThan(10.seconds)
    }
}
