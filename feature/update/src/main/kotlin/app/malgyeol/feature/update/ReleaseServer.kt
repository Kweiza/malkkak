package app.malgyeol.feature.update

import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.prepareRequest
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 가장 새 배포본이 무엇인지 묻는 주소. 초안과 시험판은 여기에 나오지 않는다. */
data class ReleaseOrigin(val url: String) {
    companion object {
        val PUBLIC = ReleaseOrigin("https://api.github.com/repos/Kweiza/malkkak/releases/latest")
    }
}

internal fun interface ReleaseServer {
    /** 가장 새 버전. 어떤 까닭으로든 알아내지 못했으면 null. */
    suspend fun latest(): AppVersion?
}

/**
 * GitHub 에 묻는다. 요청에는 주소와 앱 이름만 있다.
 *
 * @param limit 답을 다 읽을 때까지의 한도. 연결이 막혀 있으면 그 절반까지 더 걸릴 수 있다
 */
internal class GitHubReleases(
    private val origin: ReleaseOrigin,
    private val io: CoroutineDispatcher,
    private val limit: Duration,
) : ReleaseServer {
    @Inject constructor(origin: ReleaseOrigin, @IoDispatcher io: CoroutineDispatcher) : this(origin, io, 20.seconds)

    override suspend fun latest(): AppVersion? = withTimeoutOrNull(limit) {
        try {
            AppVersion.ofTag(JSON.decodeFromString<Release>(ask()).tag)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 시키지 않은 일이다. 답이 어떻게 잘못되었든 앱이 튕기면 안 된다. 앱을 켤 때마다 묻는 일이라 더 그렇다.
            null
        }
    }

    private suspend fun ask(): String = withContext(io) {
        val connection = URL(origin.url).openConnection() as HttpURLConnection
        try {
            // 막힌 연결과 읽기는 저마다의 한도로 풀리고, 그 사이사이에 전체의 한도를 본다.
            connection.prepareRequest((limit / 2).inWholeMilliseconds.toInt())
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("서버가 $code 로 답했다")
            // 조금씩 흘려 보내는 답은 읽기의 한도에 걸리지 않는다. 읽을 때마다 전체의 한도를 본다.
            connection.inputStream.readAll { ensureActive() }.decodeToString()
        } finally {
            // 스트림만 닫으면 덜 읽은 답을 마저 받으려 들 수 있다.
            connection.disconnect()
        }
    }

    private fun InputStream.readAll(onStep: () -> Unit): ByteArray {
        val taken = ByteArrayOutputStream()
        val step = ByteArray(8 * 1024)
        while (true) {
            onStep()
            val count = read(step)
            if (count < 0) return taken.toByteArray()
            taken.write(step, 0, count)
            if (taken.size() > MAX_BYTES) throw IOException("답이 너무 길다")
        }
    }

    @Serializable
    private class Release(@SerialName("tag_name") val tag: String)

    companion object {
        /** 지금의 답은 7KB 쯤이고 대부분 배포 글과 파일 목록이다. 글이 길어져도 넉넉하다. */
        const val MAX_BYTES = 256 * 1024
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
