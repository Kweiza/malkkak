package app.malgyeol.core.common.text

import com.google.common.truth.Truth.assertThat
import kotlin.random.Random
import org.junit.Test

class WordDiffTest {
    private fun diff(before: String, after: String) = diffWords(before.toWords(), after.toWords())

    @Test
    fun `바뀐 낱말만 골라낸다`() {
        assertThat(diff("이번 피그마 플러그인", "이번 Figma 플러그인")).containsExactly(
            DiffBlock(0, 1, 0, 1, isSame = true),
            DiffBlock(1, 2, 1, 2, isSame = false),
            DiffBlock(2, 3, 2, 3, isSame = true),
        ).inOrder()
    }

    @Test
    fun `끼워 넣은 곳과 지운 곳은 한쪽이 비어 있다`() {
        assertThat(diff("가 나", "가 새 나").single { !it.isSame }).isEqualTo(DiffBlock(1, 1, 1, 2, isSame = false))
        assertThat(diff("가 음 나", "가 나").single { !it.isSame }).isEqualTo(DiffBlock(1, 2, 1, 1, isSame = false))
        assertThat(diff("", "")).isEmpty()
        assertThat(diff("", "가").single()).isEqualTo(DiffBlock(0, 0, 0, 1, isSame = false))
    }

    @Test
    fun `어떤 두 글이든 빈틈없이 덮고 같다고 한 곳은 정말 같다`() {
        val random = Random(7)
        repeat(500) {
            val before = List(random.nextInt(12)) { "${random.nextInt(4)}" }
            val after = List(random.nextInt(12)) { "${random.nextInt(4)}" }
            var b = 0
            var a = 0
            for (block in diffWords(before, after)) {
                assertThat(block.beforeStart to block.afterStart).isEqualTo(b to a)
                val old = before.subList(block.beforeStart, block.beforeEnd)
                val new = after.subList(block.afterStart, block.afterEnd)
                if (block.isSame) assertThat(new).isEqualTo(old) else assertThat(old + new).isNotEmpty()
                b = block.beforeEnd
                a = block.afterEnd
            }
            assertThat(b to a).isEqualTo(before.size to after.size)
        }
    }

    @Test
    fun `통째로 다시 쓴 아주 긴 글은 한 덩어리로 본다`() {
        val blocks = diffWords(List(3_000) { "가$it" }, List(3_000) { "나$it" })
        assertThat(blocks).containsExactly(DiffBlock(0, 3_000, 0, 3_000, isSame = false))
    }
}
