package app.malgyeol

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Test

/** 설정 파일을 여는 자리는 모듈마다 있다. 하나라도 되살리기를 빠뜨리면 그 파일이 깨졌을 때 앱이 켜지지 않을 수 있다. */
class SettingsRulesTest {
    @Test
    fun `설정 파일은 모두 깨졌을 때 다시 시작한다`() {
        val opened = listOf("core", "feature").flatMap { File("..", it).walkTopDown().onEnter { folder -> folder.name !in setOf("build", "test") } }
            .filter { it.extension == "kt" }
            .flatMap { file -> OPENING.findAll(file.readText()).map { "${file.name}: ${it.value}" } }
        assertThat(opened).isNotEmpty()
        assertThat(opened.filterNot { "startOver(" in it }).isEmpty()
    }

    private companion object {
        /** 이름 다음에 바로 되살리기를 준다. 뒤에 다른 것을 더 줘도 된다. */
        val OPENING = Regex("""by preferencesDataStore\([^)]*""")
    }
}
