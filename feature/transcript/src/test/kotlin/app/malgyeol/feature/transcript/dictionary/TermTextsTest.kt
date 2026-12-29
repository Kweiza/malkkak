package app.malgyeol.feature.transcript.dictionary

import app.malgyeol.core.database.model.PortableTerm
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TermRefusal
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TermTextsTest {
    @Test
    fun `붙여 넣은 줄에서 첫 칸은 단어이고 나머지는 발음이다`() {
        val pasted = "Figma, 피그마\n\n  클로바노트  \r\nClaude Code\t클로드 코드，클로드코드、 \n, 발음만\nFigma,휘그마,피그마"
        assertThat(pasted.toPastedTerms()).containsExactly(
            PortableTerm("Figma", listOf("피그마", "휘그마"), null),
            PortableTerm("클로바노트", emptyList(), null),
            PortableTerm("Claude Code", listOf("클로드 코드", "클로드코드"), null),
        ).inOrder()
        assertThat(" \n ,".toPastedTerms()).isEmpty()
    }

    @Test
    fun `넣지 못한 것만 다시 고칠 수 있게 남긴다`() {
        val terms = "Figma, 피그마, 아\n클로바노트\n이, 이은\nRAG, 랙".toPastedTerms()
        val refusals = listOf("아", "이").map { TermRefusal(TermRefusal.Reason.TOO_SHORT, it) } + TermRefusal(TermRefusal.Reason.FULL, "RAG")
        assertThat(terms.refusedText(refusals)).isEqualTo("Figma, 아\n이, 이은\nRAG, 랙")
        assertThat(terms.refusedText(emptyList())).isEmpty()
    }

    @Test
    fun `풀어 쓴 한글과 안 보이는 글자가 섞여도 같은 단어다`() {
        assertThat("\uFEFF\u1106\u1161\u11AF\n말\u200B".toPastedTerms()).containsExactly(PortableTerm("말", emptyList(), null))
    }

    @Test
    fun `단어와 발음에서 띄어쓰기와 대소문자를 가리지 않고 찾는다`() {
        val terms = listOf(
            Term(1, "Claude Code", listOf("클로드 코드"), null),
            Term(2, "말결", emptyList(), null),
        )
        assertThat(terms.matching("claudecode").map { it.id }).containsExactly(1L)
        assertThat(terms.matching("클로드코").map { it.id }).containsExactly(1L)
        assertThat(terms.matching("말").map { it.id }).containsExactly(2L)
        assertThat(terms.matching(" ")).isEqualTo(terms)
        assertThat(terms.matching("없음")).isEmpty()
    }

    @Test
    fun `대문자 약어와 한글은 발음을 권하지 않는다`() {
        assertThat(listOf("system", "iOS", "GPU", "S24", "말결").filter(String::needsReading)).containsExactly("system", "iOS")
    }
}
