package app.malgyeol.core.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ExportFileNameTest {
    private fun name(title: String) = exportFileName(title, "srt", "녹음")

    @Test
    fun `파일 이름에 못 쓰는 글자를 뺀다`() {
        assertThat(name("12월 29일 오전 7:41 녹음")).isEqualTo("12월 29일 오전 7 41 녹음.srt")
        assertThat(name("../../etc/passwd")).isEqualTo("etc passwd.srt")
        assertThat(name("a\u0000b\nc")).isEqualTo("a b c.srt")
        assertThat(name("끝에 점...")).isEqualTo("끝에 점.srt")
    }

    @Test
    fun `남는 것이 없으면 대신할 이름을 쓴다`() {
        for (title in listOf("", "   ", "...", "???")) assertThat(name(title)).isEqualTo("녹음.srt")
    }

    @Test
    fun `긴 이름은 글자를 가르지 않고 줄인다`() {
        for (title in listOf("가".repeat(300), "😀".repeat(100), "a".repeat(500))) {
            val name = name(title)
            assertThat(name.toByteArray().size).isAtMost(204)
            assertThat(title).startsWith(name.removeSuffix(".srt"))
            assertThat(String(name.toByteArray())).isEqualTo(name)
        }
    }
}
