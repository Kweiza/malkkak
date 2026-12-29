package app.malgyeol.core.common.text

/** 글의 [start] 부터 [end] 앞까지는 원래 [original] 이었다. */
data class Swap(val start: Int, val end: Int, val original: String)

/** [isReverted] 이면 이 자리에 원래 말이 적혀 있다. */
data class SwapPlace(val start: Int, val end: Int, val isReverted: Boolean)

/**
 * [before] 의 [swaps] 가 사람이 고친 [after] 의 어디에 있는가. 그 말이 없어졌거나 또 달라졌으면 null 이다.
 *
 * 자리마다 바뀐 말과 원래 말을 둘 다 받아 주면서, 가장 많은 말이 그대로 남도록 두 글을 맞춘다.
 *
 * @param swaps 차례대로이고 겹치지 않는다.
 */
fun locateSwaps(before: String, swaps: List<Swap>, after: String): List<SwapPlace?> {
    if (before == after) return swaps.map { SwapPlace(it.start, it.end, isReverted = false) }
    val slots = buildList {
        var from = 0
        for (swap in swaps) {
            for (token in before.tokens(from, swap.start)) add(Slot(listOf(token.text)))
            add(Slot(before.tokens(swap.start, swap.end).map { it.text }, swap.original.tokens().map { it.text }, swap.original))
            from = swap.end
        }
        for (token in before.tokens(from, before.length)) add(Slot(listOf(token.text)))
    }
    val tokens = after.tokens()
    val places = Alignment(slots, tokens, after).run()
    return places.filterIndexed { i, _ -> slots[i].original != null }.map { place ->
        place?.let { SwapPlace(tokens[it.first].start, tokens[it.last].end, it.isReverted) }
    }
}

/** [now] 가 있을 자리. 바뀐 자리이면 [original] 이 있어도 된다. [originalText] 는 띄어쓰기까지 그대로인 원래 말이다. */
private class Slot(val now: List<String>, val original: List<String>? = null, val originalText: String? = null)

private class Matched(val first: Int, val last: Int, val isReverted: Boolean)

private class Alignment(private val slots: List<Slot>, private val words: List<Token>, private val text: String) {
    private val matched = arrayOfNulls<Matched>(slots.size)

    fun run(): List<Matched?> {
        // 대개 한두 곳만 다르다. 앞뒤에서 같은 만큼은 표를 만들지 않고 맞춘다.
        var i = 0
        var j = 0
        while (i < slots.size) {
            val found = longest(slots[i]) { startsAt(j, it, words.size) } ?: break
            j += put(i++, j, found)
        }
        var lastSlot = slots.size
        var lastWord = words.size
        while (lastSlot > i) {
            val found = longest(slots[lastSlot - 1]) { lastWord - it.size >= j && startsAt(lastWord - it.size, it, lastWord) } ?: break
            lastWord -= put(--lastSlot, lastWord - found.size, found)
        }
        // 통째로 다시 쓴 아주 긴 글. 표가 너무 커지므로 나머지는 없어진 것으로 본다.
        if ((lastSlot - i + 1L) * (lastWord - j + 1L) <= MAX_TABLE) matchRest(i, lastSlot, j, lastWord)
        return matched.asList()
    }

    /** 이 자리에 맞는 말. 둘 다 맞으면 긴 쪽이다. */
    private fun longest(slot: Slot, fits: (List<String>) -> Boolean): List<String>? =
        listOfNotNull(slot.now, slot.original).filter(fits).maxByOrNull { it.size }

    /** [i] 번째 자리가 [j] 번째 말부터 [found] 다. 쓴 말의 수를 돌려준다. */
    private fun put(i: Int, j: Int, found: List<String>): Int {
        val slot = slots[i]
        val last = j + found.size - 1
        // 띄어쓰기만 다른 말은 토막이 같다. 그때는 적힌 그대로를 견준다.
        val isReverted =
            if (slot.now == slot.original) text.substring(words[j].start, words[last].end) == slot.originalText else found === slot.original
        matched[i] = Matched(j, last, isReverted)
        return found.size
    }

    private fun startsAt(j: Int, wanted: List<String>?, end: Int): Boolean =
        !wanted.isNullOrEmpty() && j + wanted.size <= end && wanted.indices.all { words[j + it].text == wanted[it] }

    /** [fromSlot] 부터 [toSlot] 앞까지의 자리를 [fromWord] 부터 [toWord] 앞까지의 말에 맞춘다. */
    private fun matchRest(fromSlot: Int, toSlot: Int, fromWord: Int, toWord: Int) {
        val n = toSlot - fromSlot
        val width = toWord - fromWord + 1
        // most[i][j]: 뒤에 남은 자리와 말이 함께 가질 수 있는 가장 많은 말의 수.
        val most = IntArray((n + 1) * width)
        fun gain(i: Int, j: Int, wanted: List<String>?): Int =
            if (startsAt(fromWord + j, wanted, toWord)) wanted!!.size + most[(i + 1) * width + j + wanted.size] else -1
        for (i in n - 1 downTo 0) {
            val slot = slots[fromSlot + i]
            for (j in width - 1 downTo 0) {
                val skipped = maxOf(most[(i + 1) * width + j], if (j + 1 < width) most[i * width + j + 1] else 0)
                most[i * width + j] = maxOf(skipped, gain(i, j, slot.now), gain(i, j, slot.original))
            }
        }
        var i = 0
        var j = 0
        while (i < n && j < width - 1) {
            val slot = slots[fromSlot + i]
            val best = most[i * width + j]
            val wanted = listOf(slot.now, slot.original).firstOrNull { gain(i, j, it) == best }
            when {
                wanted != null -> {
                    j += put(fromSlot + i, fromWord + j, wanted)
                    i++
                }
                most[(i + 1) * width + j] == best -> i++
                else -> j++
            }
        }
    }
}

private class Token(val text: String, val start: Int, val end: Int)

/**
 * 맞춰 볼 단위. 띄어 쓴 말에서 문장부호는 따로 떼고, 띄어 쓰지 않는 한자와 가나는 한 글자씩이다.
 */
private fun String.tokens(from: Int = 0, to: Int = length): List<Token> = buildList {
    var at = from
    while (at < to) {
        val start = at
        if (this@tokens[at].isWhitespace()) { at++; continue }
        if (this@tokens[at].isWordPart()) while (at < to && this@tokens[at].isWordPart()) at++ else at++
        add(Token(substring(start, at), start, at))
    }
}

private fun Char.isWordPart() = isLetterOrDigit() && !Character.isIdeographic(code) && this !in '\u3040'..'\u30FF'

private const val MAX_TABLE = 4_000_000L
