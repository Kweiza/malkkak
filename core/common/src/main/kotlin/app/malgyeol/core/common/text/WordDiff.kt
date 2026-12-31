package app.malgyeol.core.common.text

/** 두 낱말 목록의 한 구간. 끝 자리는 넣지 않는다. 모두 이어 붙이면 양쪽을 빈틈없이 덮는다. */
data class DiffBlock(
    val beforeStart: Int,
    val beforeEnd: Int,
    val afterStart: Int,
    val afterEnd: Int,
    /** 양쪽이 같은 낱말이다. 아니면 앞쪽 낱말들이 뒤쪽 낱말들로 바뀌었다. 한쪽이 비면 지웠거나 끼워 넣었다. */
    val isSame: Boolean,
)

/** 고친 글은 언제나 이 꼴로 저장한다. 낱말 사이는 빈칸 하나다. */
fun String.tidy(): String = trim().replace(BLANKS, " ")

/** [tidy] 한 글의 낱말. */
fun String.toWords(): List<String> = tidy().let { if (it.isEmpty()) emptyList() else it.split(' ') }

/** 차례를 지키며 가장 많은 낱말이 그대로 남도록 맞춘다(최장 공통 부분열). 무엇을 그대로인 것으로 볼지는 [isSame] 이 정한다. */
fun diffWords(before: List<String>, after: List<String>, isSame: (String, String) -> Boolean = String::equals): List<DiffBlock> {
    val shorter = minOf(before.size, after.size)
    var head = 0
    while (head < shorter && isSame(before[head], after[head])) head++
    var tail = 0
    while (tail < shorter - head && isSame(before[before.size - 1 - tail], after[after.size - 1 - tail])) tail++

    val blocks = BlockBuilder()
    repeat(head) { blocks.same() }
    blocks.middle(before.subList(head, before.size - tail), after.subList(head, after.size - tail), isSame)
    repeat(tail) { blocks.same() }
    return blocks.build()
}

private fun BlockBuilder.middle(before: List<String>, after: List<String>, isSame: (String, String) -> Boolean) {
    val n = before.size
    val m = after.size
    // 통째로 다시 쓴 아주 긴 글. 표가 너무 커지므로 한 덩어리가 바뀐 것으로 본다.
    if (n.toLong() * m > MAX_TABLE) return changed(n, m)
    // common[i][j]: before[i..] 와 after[j..] 가 함께 가질 수 있는 가장 많은 낱말 수.
    val width = m + 1
    val common = IntArray((n + 1) * width)
    for (i in n - 1 downTo 0) {
        for (j in m - 1 downTo 0) {
            common[i * width + j] =
                if (isSame(before[i], after[j])) common[(i + 1) * width + j + 1] + 1
                else maxOf(common[(i + 1) * width + j], common[i * width + j + 1])
        }
    }
    var i = 0
    var j = 0
    while (i < n && j < m) {
        when {
            isSame(before[i], after[j]) -> { same(); i++; j++ }
            common[(i + 1) * width + j] >= common[i * width + j + 1] -> { changed(1, 0); i++ }
            else -> { changed(0, 1); j++ }
        }
    }
    changed(n - i, m - j)
}

/** 이어진 것을 한 구간으로 모은다. */
private class BlockBuilder {
    private val blocks = mutableListOf<DiffBlock>()

    fun same() = add(1, 1, isSame = true)

    fun changed(before: Int, after: Int) {
        if (before > 0 || after > 0) add(before, after, isSame = false)
    }

    private fun add(before: Int, after: Int, isSame: Boolean) {
        val last = blocks.lastOrNull()
        if (last?.isSame == isSame) {
            blocks[blocks.lastIndex] = last.copy(beforeEnd = last.beforeEnd + before, afterEnd = last.afterEnd + after)
        } else {
            val b = last?.beforeEnd ?: 0
            val a = last?.afterEnd ?: 0
            blocks += DiffBlock(b, b + before, a, a + after, isSame)
        }
    }

    fun build(): List<DiffBlock> = blocks
}

private const val MAX_TABLE = 4_000_000L
private val BLANKS = Regex("\\s+")
