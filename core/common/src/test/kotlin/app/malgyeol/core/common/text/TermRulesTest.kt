package app.malgyeol.core.common.text

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TermRulesTest {
    private val rules = listOf(
        TermRule("피그마", "Figma"), TermRule("랙", "RAG"), TermRule("디자인", "디자인 시스템"),
        TermRule("클로드 코드", "Claude Code"), TermRule("클로드", "Claude"),
    )

    private fun replaced(text: String) = replaceTerms(text, findTerms(text, rules))

    @Test
    fun `적어 둔 말만 바꾸고 조사는 그대로 둔다`() {
        assertThat(replaced("피그마를 열고 피그마에서 보면")).isEqualTo("Figma를 열고 Figma에서 보면")
        assertThat(replaced("피구마는 다른 말이다")).isEqualTo("피구마는 다른 말이다")
    }

    @Test
    fun `긴 규칙이 먼저이고 빈칸 수는 가리지 않는다`() {
        assertThat(replaced("클로드  코드로 짜고 클로드에게")).isEqualTo("Claude Code로 짜고 Claude에게")
    }

    @Test
    fun `낱말 가운데는 찾지 않고 다른 말의 앞부분이면 표시한다`() {
        assertThat(findTerms("트랙을 돌다", rules)).isEmpty()
        assertThat(findTerms("랙을 쓰고 랙커룸에서", rules).map { it.isWholeWord }).containsExactly(true, false).inOrder()
        assertThat(findTerms("(랙)", rules).single().isWholeWord).isTrue()
        assertThat(findTerms("클로드님께서 클로드에게는 클로드네", rules).map { it.isWholeWord }).containsExactly(true, true, false).inOrder()
    }

    @Test
    fun `이미 바른 말은 건드리지 않는다`() {
        assertThat(findTerms("Figma 와 디자인 시스템을", rules)).isEmpty()
        assertThat(replaced("디자인을 보자")).isEqualTo("디자인 시스템을 보자")
        val sameLetters = listOf(TermRule("figma", "Figma"))
        assertThat(findTerms("Figma 와 FIGMA", sameLetters).map { it.start }).containsExactly(8)
    }

    @Test
    fun `고른 자리만 바뀐다`() {
        val text = "피그마 피그마 피그마"
        assertThat(replaceTerms(text, listOf(findTerms(text, rules)[1]))).isEqualTo("피그마 Figma 피그마")
    }

    @Test
    fun `빈 규칙은 무시한다`() {
        assertThat(findTerms("아무 말", listOf(TermRule(" ", "값"), TermRule("아무", " ")))).isEmpty()
    }
}
