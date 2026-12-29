package app.malgyeol.core.export

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** 확실하지 않은 화자가 어느 형식에서도 확정된 것처럼 보이지 않는다. */
class SpeakerTest {
    private val named = person(2, "이 대리", isUncertain = true)

    @Test
    fun `불확실한 화자는 모든 형식이 밝힌다`() {
        val document = documentOf(spoken(0, "그렇게 하시죠", named))
        for (format in ExportFormat.entries) for (names in listOf(true, false)) {
            val text = document.render(format, ExportOptions(includeSpeakerNames = names), labels)
            val mark = if (format == ExportFormat.JSON) "\"status\": \"uncertain\"" else "불확실"
            assertWithMessage("$format, 이름 $names").that(text).contains(mark)
            assertWithMessage("$format, 이름 $names").that(text.contains("이 대리")).isEqualTo(names)
        }
    }

    @Test
    fun `모르는 화자에게 번호를 지어 주지 않는다`() {
        val document = documentOf(spoken(0, "누구지", ExportSpeaker.Unknown))
        for (format in ExportFormat.entries) {
            val text = document.render(format, ExportOptions(), labels)
            assertWithMessage("$format").that(text).doesNotContain("화자 1")
            assertWithMessage("$format").that(text).contains(if (format == ExportFormat.JSON) "\"unknown\"" else "화자 모름")
        }
    }

    @Test
    fun `화자를 나누지 않았으면 화자 자리가 없다`() {
        val document = documentOf(spoken(0, "혼잣말"))
        for (format in ExportFormat.entries - ExportFormat.JSON) {
            assertWithMessage("$format").that(document.render(format, ExportOptions(), labels)).doesNotContain("화자")
        }
        assertThat(document.render(ExportFormat.JSON, ExportOptions(), labels)).contains("\"not_separated\"")
    }

    @Test
    fun `화자를 빼면 화자에 관한 것은 아무것도 남지 않는다`() {
        val document = documentOf(
            spoken(0, "하나 둘", person(1, "김 팀장", isUncertain = true)) { _, word ->
                word.copy(isSpeakerUncertain = true, isOverlapped = true)
            },
        )
        for (format in ExportFormat.entries) {
            val text = document.render(format, ExportOptions(includeSpeakers = false), labels)
            for (trace in listOf("김 팀장", "화자", "불확실", "겹쳐", "speaker", "overlapped")) {
                assertWithMessage("$format").that(text).doesNotContain(trace)
            }
        }
    }

    @Test
    fun `전사하지 못한 구간은 빠뜨리지 않고 사람이 채운 글은 원문을 고를 때만 감춘다`() {
        val lost = ExportUtterance(2_000, 30_000, ExportSpeaker.Unknown, originalText = "", isFailed = true)
        val filled = documentOf(lost.copy(editedText = "들어 보니 이 말이다"))
        val original = ExportOptions(version = TextVersion.ORIGINAL)

        assertThat(documentOf(lost).render(ExportFormat.TXT, ExportOptions(), labels)).contains("[00:00:02] (전사하지 못한 부분)\n")
        assertThat(documentOf(lost).render(ExportFormat.SRT, ExportOptions(), labels))
            .contains("00:00:02,000 --> 00:00:09,000\r\n(전사하지 못한 부분)")
        assertThat(filled.render(ExportFormat.TXT, ExportOptions(), labels)).contains("화자 모름: 들어 보니 이 말이다")
        assertThat(filled.render(ExportFormat.TXT, original, labels)).contains("(전사하지 못한 부분)")
        assertThat(filled.render(ExportFormat.JSON, original, labels)).contains("\"is_failed\": true")
    }
}
