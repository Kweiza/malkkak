package app.malgyeol.core.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SubtitleTest {
    private fun ExportDocument.srt(options: ExportOptions = ExportOptions()) = render(ExportFormat.SRT, options, labels)
    private fun ExportDocument.vtt(options: ExportOptions = ExportOptions()) = render(ExportFormat.VTT, options, labels)

    private data class Shown(val start: Long, val end: Long, val lines: List<String>)

    /** 규격을 글자 그대로 따르는지 보려고 일부러 엄하게 읽는다. */
    private fun readSrt(text: String): List<Shown> {
        val blocks = text.removeSuffix("\r\n\r\n").split("\r\n\r\n")
        return blocks.mapIndexed { index, block ->
            val lines = block.split("\r\n")
            assertThat(lines[0]).isEqualTo("${index + 1}")
            read(lines.drop(1), ',')
        }
    }

    private fun readVtt(text: String): List<Shown> {
        val blocks = text.removeSuffix("\n").split("\n\n")
        assertThat(blocks.first()).isEqualTo("WEBVTT")
        return blocks.drop(1).map { read(it.split("\n"), '.') }
    }

    private fun read(lines: List<String>, mark: Char): Shown {
        val clock = """(\d{2,}):([0-5]\d):([0-5]\d)[$mark](\d{3})"""
        val match = checkNotNull(Regex("$clock --> $clock").matchEntire(lines.first())) { "시각 줄이 아니다: ${lines.first()}" }
        val numbers = match.groupValues.drop(1).map(String::toLong)
        fun millis(at: Int) = ((numbers[at] * 60 + numbers[at + 1]) * 60 + numbers[at + 2]) * 1000 + numbers[at + 3]
        return Shown(millis(0), millis(4), lines.drop(1)).also {
            assertThat(it.end).isGreaterThan(it.start)
            assertThat(it.lines).isNotEmpty()
            assertThat(it.lines.none(String::isBlank)).isTrue()
        }
    }

    @Test
    fun `한 줄은 마흔 칸, 한 자막은 두 줄과 7초를 넘지 않는다`() {
        for (cue in readSrt(meeting.srt()) + readVtt(meeting.vtt())) {
            assertThat(cue.lines.size).isAtMost(2)
            cue.lines.forEach { assertThat(it.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").columns()).isAtMost(40) }
            assertThat(cue.end - cue.start).isAtMost(7_000)
        }
    }

    @Test
    fun `SRT 는 겹치지 않고 VTT 는 겹친 시각을 지킨다`() {
        val together = documentOf(
            spoken(10_000, "제가 먼저 말씀드리면 이 안건은", person(1), step = 1_000),
            spoken(10_200, "네네", person(2), step = 300),
            spoken(10_400, "맞아요", person(3), step = 300),
        )
        val srt = readSrt(together.srt())
        srt.zipWithNext { a, b -> assertThat(b.start).isAtLeast(a.end) }
        assertThat(srt.map { it.lines.single() }).containsExactly(
            "화자 1: 제가 먼저 말씀드리면 이 안건은", "화자 2: 네네", "화자 3: 맞아요",
        ).inOrder()
        srt.forEach { assertThat(it.end - it.start).isAtLeast(500) }

        val vtt = readVtt(together.vtt())
        assertThat(vtt.map { it.start }).containsExactly(10_000L, 10_200L, 10_400L).inOrder()
        assertThat(vtt.first().end).isEqualTo(15_000)
    }

    @Test
    fun `순서가 뒤섞여 들어와도 시작 시각 순서로 낸다`() {
        val shuffled = documentOf(spoken(9_000, "나중"), spoken(1_000, "먼저"))
        assertThat(readVtt(shuffled.vtt()).map { it.lines.single() }).containsExactly("먼저", "나중").inOrder()
    }

    @Test
    fun `한 시간과 백 시간을 넘는 시각`() {
        val long = documentOf(spoken(3_599_999, "하나"), spoken(3_600_000, "둘"), spoken(360_000_000 + 61_007, "셋"))
        assertThat(long.srt()).contains("00:59:59,999 --> ")
        assertThat(long.vtt()).contains("01:00:00.000 --> ")
        assertThat(long.srt()).contains("100:01:01,007 --> ")
    }

    @Test
    fun `글 안의 빈 줄과 표시가 자막을 끊지 않는다`() {
        val text = "첫 줄\r\n\r\n2\r\n00:00:01,000 --> 00:00:02,000\u0000 <i>끝</i> {\\an8}위 a < b & c"
        val tricky = documentOf(untimed(0, 8_000, ExportSpeaker.NotSeparated, text))
        assertThat(readSrt(tricky.srt()).flatMap { it.lines }.joinToString(" "))
            .isEqualTo("첫 줄 2 00:00:01,000 --＞ 00:00:02,000 ＜i>끝＜/i> ｛\\an8}위 a < b & c")
        assertThat(readVtt(tricky.vtt()).flatMap { it.lines }.joinToString(" "))
            .isEqualTo("첫 줄 2 00:00:01,000 --&gt; 00:00:02,000 &lt;i&gt;끝&lt;/i&gt; {\\an8}위 a &lt; b &amp; c")
    }

    @Test
    fun `고친 말은 그 자리에 있던 시간을 통째로 쓰고 안을 나누지 않는다`() {
        val eight = spoken(10_000, "하나 둘 셋 넷 다섯 여섯 일곱 여덟", step = 1_000)
        val words = (1..12).joinToString(" ") { "새로쓴말$it" }
        val cues = readVtt(documentOf(eight.rewritten(1, 6, words)).vtt())
        assertThat(cues.map { it.start to it.end })
            .containsExactly(10_000L to 11_000L, 11_000L to 17_000L, 17_000L to 18_000L).inOrder()
        assertThat(cues[1].lines.joinToString(" ")).isEqualTo(words) // 두 줄을 넘어도 한 자막이다.
        assertThat(cues[1].lines.size).isGreaterThan(2)
    }

    @Test
    fun `언제 한 말인지 모르는 글은 앞말의 자막에 붙고 시각을 늘리지 않는다`() {
        val line = spoken(5_000, "가 나", step = 1_000)
        fun only(utterance: ExportUtterance) = readVtt(documentOf(utterance).vtt()).single()
        assertThat(only(line.inserted(2, "끼운 말"))).isEqualTo(Shown(5_000, 7_000, listOf("가 나 끼운 말")))
        assertThat(only(line.inserted(0, "끼운 말"))).isEqualTo(Shown(5_000, 7_000, listOf("끼운 말 가 나")))

        // 앞 낱말의 자막이 이미 찼으면 그 낱말과 함께 다음 자막으로 간다.
        val long = spoken(0, List(9) { "여덟칸은$it" }.joinToString(" "), step = 500)
        val cues = readVtt(documentOf(long.inserted(8, "이만큼이나 되는 말을 통째로 끼워 넣었다")).vtt())
        val withInserted = cues.single { cue -> cue.lines.any { "끼워" in it } }
        assertThat(withInserted.lines.first()).startsWith("여덟칸은7 이만큼이나")
        assertThat(withInserted.start).isEqualTo(3_500)
    }

    @Test
    fun `시각을 맞추지 못한 발화는 발화의 처음과 끝만 쓴다`() {
        val text = (1..30).joinToString(" ") { "낱말$it" }
        val cue = readVtt(documentOf(untimed(20_000, 50_000, person(1), text)).vtt()).single()
        assertThat(cue.start to cue.end).isEqualTo(20_000L to 50_000L)
        assertThat(cue.lines.joinToString(" ")).isEqualTo("화자 1: $text")
    }

    @Test
    fun `자막을 나누면 불확실하다는 말은 그 단어가 든 자막에만 붙는다`() {
        val words = "하나 둘 셋 넷 다섯 여섯 일곱 여덟 아홉 열 열하나 열둘 열셋 열넷 열다섯 열여섯"
        val half = spoken(0, words, person(1)) { index, word -> word.copy(isSpeakerUncertain = index == 15) }
        val shown = readSrt(documentOf(half).srt()).map { it.lines.first() }
        assertThat(shown.first()).startsWith("화자 1: ")
        assertThat(shown.last()).startsWith("화자 1 (일부 불확실):")

        // 그 단어를 고쳤으면 고친 말이 든 자막이 밝힌다.
        assertThat(readSrt(documentOf(half.rewritten(15, 15, "십육")).srt()).last().lines.first()).startsWith("화자 1 (일부 불확실):")
    }

    @Test
    fun `쉬지 않고 한 시간을 말한 것을 통째로 고쳐도 끝난다`() {
        val hour = spoken(0, (1..9_000).joinToString(" ") { "말$it" })
        val cues = readSrt(documentOf(hour.rewritten(0, 8_999, (1..9_000).joinToString(" ") { "글$it" })).srt())
        assertThat(cues.flatMap { it.lines }.joinToString(" ").split(" ")).hasSize(9_000)
    }

    @Test
    fun `띄어쓰기 없는 긴 글은 줄 길이에서 나누되 글자를 잃지 않는다`() {
        val address = "https://example.com/" + "가👨‍👩‍👧나".repeat(30)
        val cues = readVtt(documentOf(untimed(0, 5_000, person(1), address)).vtt())
        assertThat(cues.flatMap { it.lines }.joinToString("").replace("화자 1:", "").trim()).isEqualTo(address)
        cues.flatMap { it.lines }.forEach { assertThat(it).doesNotContain("\uFFFD") }
    }

    @Test
    fun `길이가 0 이거나 거꾸로 된 발화도 규격에 맞는다`() {
        val odd = documentOf(
            untimed(5_000, 5_000, person(1), "네"),
            untimed(6_000, 5_500, person(2), "아니요"),
            untimed(7_000, 9_000, person(2), "   \n "),
        )
        assertThat(readSrt(odd.srt())).hasSize(2)
        assertThat(readVtt(odd.vtt())).hasSize(2)
    }

    @Test
    fun `전사가 비었으면 자막도 비었다`() {
        assertThat(documentOf().srt()).isEmpty()
        assertThat(documentOf().vtt()).isEqualTo("WEBVTT\n")
    }
}
