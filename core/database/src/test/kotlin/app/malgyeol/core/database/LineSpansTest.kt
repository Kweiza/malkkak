package app.malgyeol.core.database

import app.malgyeol.core.database.model.LineSpan
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.LineSplit
import app.malgyeol.core.database.model.LineWord
import app.malgyeol.core.database.model.SpokenTime
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.database.model.spans
import app.malgyeol.core.database.model.splitAt
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LineSpansTest {
    /** 단어 i 는 i 초에 시작해 0.8초 동안 말한다. */
    private fun line(original: String, text: String = original): TranscriptLine {
        val words = original.split(' ').mapIndexed { i, it ->
            LineWord(it, i * 1_000L, i * 1_000L + 800, false, isOverlapped = it == "겹침", isRecovered = it.startsWith("작은"))
        }
        return TranscriptLine(1, 0, 9_000, LineSpeaker.Unknown, text, words, originalText = original)
    }

    private fun times(line: TranscriptLine) = line.spans().map { span -> span.text to span.time?.let { it.startMillis to it.endMillis } }

    @Test
    fun `고치지 않은 줄은 단어마다 엔진의 시각을 쓴다`() {
        assertThat(times(line("하나 둘"))).containsExactly("하나" to (0L to 800L), "둘" to (1_000L to 1_800L)).inOrder()
    }

    @Test
    fun `바뀐 낱말들은 원래 자리의 처음과 끝을 통째로 쓴다`() {
        assertThat(times(line("이번 데이터 레이크 는 좋다", "이번 데이터레이크는 정말 좋다"))).containsExactly(
            "이번" to (0L to 800L), "데이터레이크는 정말" to (1_000L to 3_800L), "좋다" to (4_000L to 4_800L),
        ).inOrder()
    }

    @Test
    fun `끼워 넣은 글에는 시각을 지어 붙이지 않고 지운 낱말은 빠진다`() {
        assertThat(times(line("가 음 나", "가 나 다"))).containsExactly("가" to (0L to 800L), "나" to (2_000L to 2_800L), "다" to null).inOrder()
        assertThat(line("가 나", "").spans()).isEmpty()
    }

    @Test
    fun `시각을 못 맞춘 구간은 시각 없는 한 토막이다`() {
        val untimed = TranscriptLine(1, 0, 9_000, LineSpeaker.Unknown, "시각 모름", emptyList())
        assertThat(untimed.spans()).containsExactly(LineSpan("시각 모름", time = null))
    }

    @Test
    fun `바뀐 토막은 겹친 말이었다는 표시를 물려받는다`() {
        val span = line("가 겹침 나", "가 고침 나").spans()[1]
        assertThat(span).isEqualTo(LineSpan("고침", SpokenTime(1_000, 1_800), isOverlapped = true, isEdited = true))
    }

    @Test
    fun `되찾은 말은 고친 낱말만 표시가 없어지고 나머지는 남는다`() {
        fun recovered(text: String) = line("가 작은1 작은2 작은3 나", text).spans().filter { it.isRecovered }.map { it.text }
        assertThat(recovered("가 작은1 작은2 작은3 나")).containsExactly("작은1", "작은2", "작은3").inOrder()
        assertThat(recovered("가 작은1 고침 작은3 나")).containsExactly("작은1", "작은3").inOrder()
        assertThat(recovered("고침 작은1 작은3 나 더함")).containsExactly("작은1", "작은3").inOrder()
        assertThat(recovered("가 작은1작은2작은3 나")).isEmpty()
    }

    @Test
    fun `커서 자리에서 나눈다`() {
        val line = line("가 나 다 라")
        assertThat(line("가 나나 다").splitAt("가 나나 다", 3)).isEqualTo(LineSplit(1, "가", "나나 다")) // 낱말 가운데면 그 앞
        assertThat(line.splitAt("가 나 다 라", 2)).isEqualTo(LineSplit(1, "가", "나 다 라"))
        assertThat(line.splitAt("가 나 다 라", 4)).isEqualTo(LineSplit(2, "가 나", "다 라"))
        assertThat(line.splitAt("가 나 다 라", 0)).isNull()
        assertThat(line.splitAt("가 나 다 라", 7)).isNull()
    }

    @Test
    fun `고친 토막의 경계에서는 나눌 수 있고 가운데에서는 나눌 수 없다`() {
        val line = line("가 나 다 라")
        val edited = "가 새 글 라" // 「나 다」가 「새 글」로 바뀌었다.
        assertThat(line.splitAt(edited, 2)).isEqualTo(LineSplit(1, "가", "새 글 라"))
        assertThat(line.splitAt(edited, 4)).isNull()
        assertThat(line.splitAt(edited, 6)).isEqualTo(LineSplit(3, "가 새 글", "라"))
        // 끼워 넣은 글은 앞뒤 어느 쪽에 붙여도 원래 단어의 경계가 같다.
        assertThat(line.splitAt("가 나 새 글 다 라", 6)).isEqualTo(LineSplit(2, "가 나 새", "글 다 라"))
    }
}
