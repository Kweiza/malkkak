package app.malgyeol.feature.transcript

import app.malgyeol.core.database.model.LineChange
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.LineWord
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.Transcript
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.database.model.TranscriptVersion
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TranscriptPageTest {
    private val first = Speaker(1, 1, "박준성")
    private val second = Speaker(2, 2, null)

    /** 단어마다 1초 간격으로 0.5초씩 말한다. */
    private fun line(id: Long, start: Long, text: String, speaker: LineSpeaker = LineSpeaker.Known(first)): TranscriptLine {
        val words = text.split(' ').mapIndexed { i, it -> LineWord(it, start + i * 1_000, start + i * 1_000 + 500, false, false) }
        return TranscriptLine(id, start, words.last().endMillis, speaker, text, words)
    }

    private fun page(vararg lines: TranscriptLine) =
        TranscriptPage(Transcript(lines.toList(), listOf(first, second)), TranscriptVersion.CORRECTED)

    @Test
    fun `재생 위치의 칸과 토막을 고른다`() {
        val rows = page(line(1, 1_000, "가 나"), line(2, 5_000, "다")).rows
        assertThat(rows.playingAt(999)).isNull()
        assertThat(rows.playingAt(1_000)).isEqualTo(PlayingPlace(0, 0))
        assertThat(rows.playingAt(1_800)).isEqualTo(PlayingPlace(0, 0)) // 낱말 사이의 짧은 틈
        assertThat(rows.playingAt(2_000)).isEqualTo(PlayingPlace(0, 1))
        assertThat(rows.playingAt(4_000)).isEqualTo(PlayingPlace(0, null)) // 긴 침묵
        assertThat(rows.playingAt(99_000)).isEqualTo(PlayingPlace(1, null))
        assertThat(emptyList<TranscriptRow>().playingAt(0)).isNull()
    }

    @Test
    fun `긴 줄은 문장 끝에서 여러 칸으로 나뉘고 글은 하나도 빠지지 않는다`() {
        val text = List(200) { if (it % 45 == 44) "끝$it." else "말$it" }.joinToString(" ")
        val rows = page(line(1, 0, text)).rows
        assertThat(rows.map { it.spans.size }).containsExactly(45, 45, 45, 45, 20).inOrder()
        assertThat(rows.joinToString(" ") { it.text }).isEqualTo(text)
        assertThat(rows.map { it.startMillis }).containsExactly(0L, 45_000L, 90_000L, 135_000L, 180_000L).inOrder()
        assertThat(rows.map { it.isLastPart }).containsExactly(false, false, false, false, true).inOrder()
        for (row in rows) {
            assertThat(text.substring(row.textStart, row.textStart + row.text.length)).isEqualTo(row.text)
            for (it in row.spans) assertThat(row.text.substring(it.start, it.end)).isEqualTo(it.span.text)
        }
        val endless = page(line(1, 0, List(200) { "말" }.joinToString(" "))).rows
        assertThat(endless.map { it.spans.size }).containsExactly(80, 80, 40).inOrder()
    }

    @Test
    fun `바꿔 적은 단어를 칸 안의 자리로 옮기고 되돌린 것은 뺀다`() {
        val text = List(60) { if (it == 39) "여기." else if (it == 40) "system" else "말" }.joinToString(" ")
        fun change(id: Int, word: String, shown: String, isReverted: Boolean = false) =
            text.indexOf(shown).let { LineChange(id, word, "들린 말", "들린 말", it, it + shown.length, isReverted) }
        val changes = listOf(change(0, "여기. system", "여기. system"), change(1, "system", "system"), change(2, "말", "말", isReverted = true))
        val page = page(line(1, 0, text).copy(changes = changes))
        assertThat(page.rows.flatMap { row -> row.words.map { Triple(row.part, row.text.substring(it.start, it.end), it.change.id) } }).containsExactly(
            Triple(0, "여기.", 0), Triple(1, "system", 0), Triple(1, "system", 1),
        ).inOrder()
        assertThat(page.countOf("여기. system")).isEqualTo(1)
        assertThat(page.countOf("말")).isEqualTo(0)
        assertThat(page(line(1, 0, "말")).hasWords).isFalse()
    }

    @Test
    fun `되찾은 말은 이어진 것끼리 묶어 칸마다 읽어 준다`() {
        fun recovering(line: TranscriptLine, vararg at: Int) =
            line.copy(words = line.words.mapIndexed { i, word -> word.copy(isRecovered = i in at) })
        fun recovered(line: TranscriptLine) = page(line).rows.map { it.recovered }
        assertThat(recovered(recovering(line(1, 0, "가 나 다 라 마"), 0, 2, 3))).containsExactly(listOf("가", "다 라"))
        assertThat(recovered(recovering(line(1, 0, "가 나"), 0, 1))).containsExactly(listOf("가 나"))
        assertThat(recovered(recovering(line(1, 0, "가 나 다"), 0, 1, 2).copy(text = "가 고침 다"))).containsExactly(listOf("가", "다"))
        val long = List(60) { if (it == 39) "끝." else "말" }.joinToString(" ")
        assertThat(recovered(recovering(line(1, 0, long), 38, 39, 40))).containsExactly(listOf("말 끝."), listOf("말")).inOrder()

        assertThat(page(line(1, 0, "가"), recovering(line(2, 5_000, "나"), 0)).hasRecovered).isTrue()
        assertThat(page(line(1, 0, "가")).hasRecovered).isFalse()
    }

    @Test
    fun `찾은 자리를 칸 안의 자리로 옮긴다`() {
        val long = List(60) { if (it == 39) "여기." else if (it == 40) "저기" else "말" }.joinToString(" ")
        val rows = page(line(1, 0, "데이터 레이크"), line(2, 90_000, long)).rows
        assertThat(rows).hasSize(3)
        assertThat(rows.search("데이터레이크")).containsExactly(SearchMatch(0, 0, 7))
        assertThat(rows.search("저기")).containsExactly(SearchMatch(2, 0, 2))
        val across = rows.search("여기.저기").single()
        assertThat(rows[across.row].text.substring(across.start, across.end)).isEqualTo("여기.")
        assertThat(rows.search(" ")).isEmpty()
    }

    @Test
    fun `다른 화면에서 찾은 줄이면 그 줄의 그 말로 간다`() {
        val long = List(60) { if (it == 39) "여기." else if (it == 45) "예산안을" else "말" }.joinToString(" ")
        val rows = page(line(1, 0, "예산 하나"), line(2, 90_000, long), line(3, 200_000, "예산 셋")).rows
        val place = rows.placeOf(FoundPlace(lineId = 2, "예산"))!!
        assertThat(rows[place.row].line.id to rows[place.row].part).isEqualTo(2L to 1)
        assertThat(rows[place.row].text.substring(place.start, place.end)).isEqualTo("예산")
        // 재생 위치도 줄의 처음이 아니라 그 말이다.
        assertThat(rows[place.row].startOf(place.start)).isEqualTo(90_000L + 45 * 1_000)
        assertThat(rows.placeOf(FoundPlace(lineId = 9, "예산"))).isNull()
        assertThat(rows.placeOf(FoundPlace(lineId = 1, "없는 말"))).isNull()
    }

    @Test
    fun `화자별 시간에서 추정과 모름을 따로 센다`() {
        val removed = line(5, 50_000, "환청").copy(text = "", originalText = "환청")
        val failed = TranscriptLine(6, 60_000, 90_000, LineSpeaker.Unknown, "", emptyList(), isFailed = true)
        val page = page(
            line(1, 0, "가 나"), line(2, 10_000, "다", LineSpeaker.Likely(first)), line(3, 20_000, "라", LineSpeaker.Unknown), removed, failed,
        )
        assertThat(page.shares).containsExactly(
            SpeakerShare(first, 2, 2_000, 500), SpeakerShare(second, 0, 0, 0), SpeakerShare(null, 1, 500, 0),
        ).inOrder()
    }

    @Test
    fun `세 시간 삼만 단어를 짧은 시간에 셈한다`() {
        val lines = List(3_000) { line(it.toLong(), it * 12_000L, "가나 다라 마바 사아 자차 카타 파하 거너 더러 머버 서어") }
        val startedAt = System.nanoTime()
        val page = page(*lines.toTypedArray())
        val found = page.rows.search("더러머버")
        val millis = (System.nanoTime() - startedAt) / 1_000_000
        assertThat(lines.sumOf { it.words.size }).isAtLeast(30_000)
        assertThat(found).hasSize(3_000)
        assertThat(millis).isLessThan(3_000) // 바쁜 맥에서도 넉넉한 한계. 실제 수치는 보고에 적는다.
        println("30k: ${millis}ms")
    }
}
