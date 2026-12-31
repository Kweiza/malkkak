package app.malgyeol

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Test

/** 문서의 라이브러리 표가 릴리스 앱에 실제로 들어가는 것과 같은지 본다. 목록은 licensee 플러그인이 POM 에서 뽑는다. */
class LicensesTest {
    private val artifacts = Json { ignoreUnknownKeys = true }
        .decodeFromString<List<Artifact>>(File(checkNotNull(System.getProperty("malgyeol.artifacts"))).readText())

    @Test
    fun `앱에 전문을 담은 라이선스만 쓴다`() {
        // 새 라이선스가 생기면 feature/settings 의 License 에 전문을 더한 뒤에 여기에 적는다. 없으면 라이선스 화면을 열 때 앱이 죽는다.
        assertThat(artifacts.map { it.license }.toSet()).containsExactly("Apache-2.0", "BSD-3-Clause")
    }

    @Test
    fun `문서의 라이브러리 표가 실제 의존성과 같다`() {
        val table = artifacts.sortedBy { "${it.groupId}:${it.artifactId}" }
            .joinToString("\n") { "| ${it.groupId}:${it.artifactId} | ${it.version} | ${it.license} |" }
        val written = File("../docs/THIRD_PARTY_LICENSES.md").readText()
            .substringAfter("<!-- 라이브러리 시작 -->").substringBefore("<!-- 라이브러리 끝 -->")
            .lines().filter { it.startsWith("| ") && ':' in it }.joinToString("\n")
        val fresh = File("build/third-party-libraries.md").apply { writeText(table + "\n") }
        assertWithMessage("docs/THIRD_PARTY_LICENSES.md 의 표를 app/${fresh.path} 의 것으로 바꾼다").that(written).isEqualTo(table)
    }

    @Serializable
    private data class Artifact(val groupId: String, val artifactId: String, val version: String, val spdxLicenses: List<Spdx>) {
        val license get() = spdxLicenses.joinToString(", ") { it.identifier }
    }

    @Serializable
    private data class Spdx(val identifier: String)
}
