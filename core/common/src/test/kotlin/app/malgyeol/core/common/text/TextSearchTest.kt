package app.malgyeol.core.common.text

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TextSearchTest {
    private fun found(text: String, query: String) = findText(text, query).map { text.substring(it.start, it.end) }

    @Test
    fun `띄어쓰기와 대소문자를 가리지 않고 모두 찾는다`() {
        assertThat(found("데이터 레이크와 데이터레이크", "데이터레이크")).containsExactly("데이터 레이크", "데이터레이크").inOrder()
        assertThat(found("Figma 와 FIGMA", " fig ma ")).containsExactly("Figma", "FIGMA").inOrder()
        assertThat(found("네네네", "네네")).containsExactly("네네")
        assertThat(found("없는 말", "다른")).isEmpty()
        assertThat(found("아무 말", "  ")).isEmpty()
    }
}
