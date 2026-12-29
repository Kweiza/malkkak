package app.malgyeol.core.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MarkdownTest {
    @Test
    fun `서식으로 읽힐 표시만 막는다`() {
        val expected = mapOf(
            "# 제목" to "\\# 제목",
            "## 제목" to "#\\# 제목",
            "#해시태그" to "#해시태그",
            "- 목록" to "\\- 목록",
            "2026. 12. 29" to "2026\\. 12. 29",
            "1.5배 늘었다" to "1.5배 늘었다",
            "a*b_c`d" to "a\\*b\\_c\\`d",
            "<script> & [링크](주소)" to "\\<script\\> \\& \\[링크\\](주소)",
            "C:\\폴더" to "C:\\\\폴더",
            "그냥 말 - 그리고 #1" to "그냥 말 - 그리고 #1",
        )
        assertThat(expected.keys.associateWith { it.escapeMarkdown() }).isEqualTo(expected)
    }

    @Test
    fun `고친 글의 줄바꿈은 문단을 끊지 않는다`() {
        val text = documentOf(spoken(0, "원문").rewritten(0, 0, "첫 줄\n\n- 둘째 줄")).render(ExportFormat.MARKDOWN, ExportOptions(), labels)
        assertThat(text).endsWith("첫 줄\\\n\\- 둘째 줄\n")
    }
}
