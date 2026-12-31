package app.malgyeol.core.common.text

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SwapsTest {
    private val before = "이제 Figma를 열고 Claude Code에서 Figma를 봐요."
    private val swaps = listOf(swap("Figma를", "피그마를"), swap("Claude Code에서", "클로드 코드에서"), swap("Figma를", "픽마를", nth = 1))

    private fun swap(now: String, original: String, nth: Int = 0): Swap {
        var at = before.indexOf(now)
        repeat(nth) { at = before.indexOf(now, at + 1) }
        return Swap(at, at + now.length, original)
    }

    private fun located(after: String, swaps: List<Swap> = this.swaps, before: String = this.before) =
        locateSwaps(before, swaps, after).map { place -> place?.let { after.substring(it.start, it.end) to it.isReverted } }

    @Test
    fun `고치지 않은 글이면 그 자리 그대로다`() {
        assertThat(located(before)).containsExactly("Figma를" to false, "Claude Code에서" to false, "Figma를" to false).inOrder()
    }

    @Test
    fun `앞을 고치면 자리가 밀리고, 되돌린 자리와 다시 고친 자리를 가린다`() {
        assertThat(located("자, 이제부터 Figma를 열고 클로드 코드에서 그걸 봐요."))
            .containsExactly("Figma를" to false, "클로드 코드에서" to true, null).inOrder()
        assertThat(located("이제 피그마를 열고 Claude Code에서 픽마를 봐요."))
            .containsExactly("피그마를" to true, "Claude Code에서" to false, "픽마를" to true).inOrder()
        assertThat(located("")).containsExactly(null, null, null)
    }

    @Test
    fun `아주 긴 글에서도 앞을 고친 뒤의 자리를 찾는다`() {
        val long = List(3_000) { "말$it" }.joinToString(" ", postfix = " Figma를 봐요")
        val at = long.indexOf("Figma를")
        val swap = listOf(Swap(at, at + 6, "피그마를"))
        assertThat(located(long.replaceFirst("말0", "고친 말"), swap, long)).containsExactly("Figma를" to false)
        assertThat(located(long.replaceFirst("말0", "고친 말").replace("Figma를", "피그마를"), swap, long)).containsExactly("피그마를" to true)
    }

    @Test
    fun `띄어쓰기만 다른 말도 되돌렸는지 안다`() {
        val text = "어제 Johnson&Johnson 봤어요"
        val swap = listOf(Swap(3, 18, "Johnson & Johnson"))
        assertThat(located("어제는 Johnson & Johnson 봤어요", swap, text)).containsExactly("Johnson & Johnson" to true)
        assertThat(located("어제는 Johnson&Johnson 봤어요", swap, text)).containsExactly("Johnson&Johnson" to false)
    }

    @Test
    fun `바로 이웃한 두 자리도 저마다 가린다`() {
        val text = "Slack Jira 봐요"
        val both = listOf(Swap(0, 5, "슬랙"), Swap(6, 10, "지라"))
        assertThat(located("슬랙 Jira 봐요", both, text)).containsExactly("슬랙" to true, "Jira" to false).inOrder()
        assertThat(located("Slack 지라 봐요", both, text)).containsExactly("Slack" to false, "지라" to true).inOrder()
        assertThat(located("슬랙 지라 봐요", both, text)).containsExactly("슬랙" to true, "지라" to true).inOrder()
    }

    @Test
    fun `낱말 수가 달라져도, 한쪽이 다른 쪽의 앞부분이어도 헷갈리지 않는다`() {
        val joined = listOf(Swap(0, 3, "디자인 팀"))
        assertThat(located("디자인 팀 회의를 해요", joined, "디자인 회의를 해요")).containsExactly("디자인 팀" to true)
        assertThat(located("디자인 회의를 했어요", joined, "디자인 회의를 해요")).containsExactly("디자인" to false)
    }

    @Test
    fun `띄어 쓰지 않는 글에서도 다른 자리를 잃지 않는다`() {
        val text = "我们用GPU和CPU测试。"
        val both = listOf(Swap(3, 6, "级皮优"), Swap(7, 10, "西皮优"))
        assertThat(located("我们用级皮优和CPU测试。", both, text)).containsExactly("级皮优" to true, "CPU" to false).inOrder()
    }

    @Test(timeout = 5_000)
    fun `아주 긴 글을 통째로 바꿔도 멈추지 않는다`() {
        val long = (0 until 20_000).joinToString(" ") { "낱말$it" }
        val other = (0 until 20_000).joinToString(" ") { "다른말$it" }
        assertThat(locateSwaps(long, listOf(Swap(0, 3, "나")), other)).containsExactly(null)
        assertThat(located("앞 $long", listOf(Swap(0, 3, "나")), long).size).isEqualTo(1)
    }
}
