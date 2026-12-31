package app.malgyeol.core.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MarksTest {
    private val document = documentOf(spoken(1_000, "첫 줄"), spoken(4_000, "둘째 줄"), durationMillis = 0, marks = listOf(ExportMark(4_000, null), ExportMark(2_000, "혼자 볼 것")))

    @Test
    fun `고르지 않으면 어느 형식에도 넣지 않는다`() {
        for (format in ExportFormat.entries) {
            assertThat(document.render(format, ExportOptions(), labels)).isEqualTo(document.copy(marks = emptyList()).render(format, ExportOptions(), labels))
        }
    }

    @Test
    fun `시각을 빼도 글에서는 자리로, JSON 에서는 시각으로 어디인지 알 수 있다`() {
        val options = ExportOptions(includeTimestamps = false, includeMarks = true)
        assertThat(document.render(ExportFormat.TXT, options, labels)).endsWith("\n\n첫 줄\n\n(메모) 혼자 볼 것\n\n(북마크)\n\n둘째 줄\n")
        assertThat(document.render(ExportFormat.MARKDOWN, options, labels)).endsWith("\n\n첫 줄\n\n> **메모**\n>\n> 혼자 볼 것\n\n> **북마크**\n\n둘째 줄\n")
        val json = document.render(ExportFormat.JSON, options, labels).replace(Regex("\\s"), "")
        assertThat(json).contains(""""bookmarks":[{"start_ms":4000}],"memos":[{"start_ms":2000,"text":"혼자볼것"}]""")
    }

    @Test
    fun `소리가 없는 녹음이라도 한 시간을 넘긴 메모의 시각은 시까지 적는다`() {
        val late = documentOf(durationMillis = 0, marks = listOf(ExportMark(1_000, null), ExportMark(3_661_000, "늦은 메모")))
        assertThat(late.render(ExportFormat.TXT, ExportOptions(includeMarks = true), labels))
            .endsWith("\n[00:00:01] (북마크)\n\n[01:01:01] (메모) 늦은 메모\n")
    }
}
