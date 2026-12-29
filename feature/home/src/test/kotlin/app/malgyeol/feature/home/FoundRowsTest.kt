package app.malgyeol.feature.home

import app.malgyeol.core.common.text.TextPlace
import app.malgyeol.core.database.model.FoundLine
import app.malgyeol.core.database.model.FoundLines
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FoundRowsTest {
    private fun recording(id: String, title: String) = Recording(
        id = id, title = title, createdAt = 0, durationMillis = 1_000, sizeBytes = 1, state = RecordingState.SAVED,
        isRecovered = false, isFavorite = false, folderId = null, sampleRateHz = 48_000, channels = 1, inputName = null,
    )

    private fun line(id: Long) = FoundLine(id, 0, LineSpeaker.Unknown, "예산")

    @Test
    fun `제목이나 글에 있는 녹음만 남는다`() {
        val findings = Findings("주간회의", mapOf("글" to FoundLines(1, listOf(line(1)))))
        // 제목도 글처럼 띄어쓰기를 가리지 않고, 특수 문자를 글자로 본다.
        assertThat(findings.has(recording("a", "디자인 주간 회의록"))).isTrue()
        assertThat(findings.has(recording("글", "다른 제목"))).isTrue()
        assertThat(findings.has(recording("b", "다른 제목"))).isFalse()
        assertThat(Findings("100%", emptyMap()).has(recording("c", "매출 100 회의"))).isFalse()
        assertThat(Findings("a_B", emptyMap()).has(recording("d", "A_b"))).isTrue()
    }

    @Test
    fun `녹음 아래에 찾은 줄이 이어지고 남은 줄의 수를 말한다`() {
        val recordings = listOf(recording("a", "예산 회의"), recording("b", "잡담"))
        assertThat(recordings.toRows(null)).isEqualTo(recordings.map { HomeRow.Of(it) })
        val rows = recordings.toRows(Findings("예산", mapOf("b" to FoundLines(5, listOf(line(1), line(2), line(3))))))
        assertThat(rows).containsExactly(
            HomeRow.Of(recordings[0], listOf(TextPlace(0, 2))),
            HomeRow.Of(recordings[1]),
            HomeRow.Line("b", line(1)), HomeRow.Line("b", line(2)), HomeRow.Line("b", line(3)),
            HomeRow.More(recordings[1], 2),
        ).inOrder()
        assertThat(rows.map { it.key }.toSet()).hasSize(rows.size)
    }

    private fun Excerpt.marked() = places.map { text.substring(it.start, it.end) }

    @Test
    fun `앞이 길면 낱말 사이에서 자르고 찾은 자리도 함께 옮긴다`() {
        val short = "이번 주 예산을 봅시다"
        assertThat(excerptOf(short, "예산")).isEqualTo(Excerpt(short, listOf(TextPlace(5, 7))))

        val long = "지난주에 말씀드린 것처럼 올해 안에 끝내려면 예산안을 다시 봐야 해요. 예산이 모자라요"
        val cut = excerptOf(long, "예산")
        assertThat(cut.text).isEqualTo("… 것처럼 올해 안에 끝내려면 예산안을 다시 봐야 해요. 예산이 모자라요")
        assertThat(cut.marked()).containsExactly("예산", "예산")
    }

    @Test
    fun `빈칸이 없는 긴 글도 찾은 말이 앞쪽에 온다`() {
        val cut = excerptOf("가".repeat(100) + "예산" + "나".repeat(100), "예산")
        assertThat(cut.places.single().start).isLessThan(20)
        assertThat(cut.marked()).containsExactly("예산")
    }
}
