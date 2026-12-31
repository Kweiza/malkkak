package app.malgyeol

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * 로그에 음성, 전사한 글, 제목, 파일 이름이 새지 않게 막는다(SPEC 17).
 *
 * 예외를 통째로 넘기면 그 메시지에 섞인 파일 주소까지 남는다. 그래서 소스를 읽어 로그를 적는 줄의 꼴을 정해 둔다.
 * 새 값을 끼워 넣어야 하면 그 값에 사용자의 것이 들어갈 수 없는지 보고 [ALLOWED_VALUES] 에 더한다.
 */
class LogRulesTest {
    private val root = File("..")

    @Test
    fun `앱의 로그에는 정한 말과 허락한 값만 있다`() {
        val sources = root.listFiles(File::isDirectory).orEmpty().filter { it.name in setOf("app", "core", "feature") }
            .flatMap { it.walkTopDown().onEnter { folder -> folder.name !in setOf("build", "test", "androidTest", "e2e") } }
            .filter { it.extension == "kt" }
        assertThat(sources.size).isGreaterThan(100)
        assertThat(sources.flatMap { file -> file.readLines().mapNotNull { problemIn(it) }.map { "${file.name}: $it" } }).isEmpty()
    }

    @Test
    fun `네이티브 코드는 안드로이드 로그를 쓰지 않는다`() {
        val sources = File(root, "native").walkTopDown().onEnter { it.name !in setOf("build", "cli", "tests") }
            .filter { it.extension in setOf("c", "cpp", "h", "hpp") }.toList()
        assertThat(sources).isNotEmpty()
        assertThat(sources.filter { "__android_log" in it.readText() }).isEmpty()
    }

    @Test
    fun `새는 줄을 알아본다`() {
        val leaking = listOf(
            """Log.w(TAG, "실패했다", e)""",
            """Log.w(TAG, "실패했다: ${'$'}e")""",
            """Log.w(TAG, "실패했다: ${'$'}{e.message}")""",
            """Log.i("Import", "가져왔다: ${'$'}{request.info.name}")""",
            """Log.d(TAG, text)""",
            """Log.w(""",
            """e.printStackTrace()""",
            """println(line.text)""",
            """import android.util.Log.w""",
        )
        for (line in leaking) assertWithMessage(line).that(problemIn(line)).isNotNull()
        val fine = listOf(
            """Log.w(TAG, "실패했다: ${'$'}id ${'$'}{cause?.withoutMessage().orEmpty()}")""",
            """Log.i("Processing", "지금은 시작할 수 없다")""",
            """import android.util.Log""",
            """// Log.w 는 쓰지 않는다""",
        )
        for (line in fine) assertWithMessage(line).that(problemIn(line)).isNull()
    }

    /** 새는 줄이면 그 줄. */
    private fun problemIn(line: String): String? {
        val code = line.substringBefore("//").trim()
        if (OTHER_WAYS.containsMatchIn(code)) return code
        if (!LOG_CALL.containsMatchIn(code)) return null
        val message = ALLOWED_CALL.find(code)?.groupValues?.get(1) ?: return code
        return code.takeIf { VALUE.findAll(message).any { it.value.trim('$', '{', '}') !in ALLOWED_VALUES } }
    }

    private companion object {
        val LOG_CALL = Regex("""\bLog\.[a-z]+\(""")
        val ALLOWED_CALL = Regex("""\bLog\.[diw]\((?:TAG|"\w+"), "([^"]*)"\)$""")
        val VALUE = Regex("""\$\{[^}]*\}|\$\w+""")
        val OTHER_WAYS = Regex("""\bprintStackTrace\(|\bprintln?\(|\bSystem\.(out|err)\b|import android\.util\.(Log[.\s]|Slog|EventLog)""")

        val ALLOWED_VALUES = setOf(
            "e.withoutMessage()", "cause.withoutMessage()", "cause?.withoutMessage().orEmpty()",
            // 앱이 지은 임의의 표식과 정해진 이름들.
            "id", "failure", "run.stage",
        )
    }
}
