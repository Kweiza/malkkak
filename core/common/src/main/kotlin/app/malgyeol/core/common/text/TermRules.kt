package app.malgyeol.core.common.text

/** 사용자가 정한 바꾸기 규칙 하나. [heard] 라고 적힌 곳을 [term] 으로 바꾼다. */
data class TermRule(val heard: String, val term: String)

/** 규칙에 맞는 자리 하나. 바꿀지는 사람이 정한다. */
data class TermMatch(
    val start: Int,
    val end: Int,
    val replacement: String,
    /** 낱말 전체이거나 뒤에 조사만 붙었다. 아니면 다른 말의 앞부분일 수 있다. */
    val isWholeWord: Boolean,
)

/**
 * 규칙에 적힌 말이 그대로 나오는 곳만 찾는다. 소리가 비슷한 말을 짐작해 찾지 않는다.
 *
 * 낱말의 가운데에서는 찾지 않는다. 여러 규칙이 한 자리에 맞으면 긴 것을 쓰고, 이미 바른 말로 적힌 곳은 건너뛴다.
 */
fun findTerms(text: String, rules: List<TermRule>): List<TermMatch> {
    val byFirst = rules.filter { it.heard.isNotBlank() && it.term.isNotBlank() }
        .sortedByDescending { it.heard.length }
        .groupBy { it.heard.trimStart().first().lowercaseChar() }
    val found = mutableListOf<TermMatch>()
    var at = 0
    while (at < text.length) {
        val isWordStart = text[at].isLetterOrDigit() && (at == 0 || !text[at - 1].isLetterOrDigit())
        val next = if (isWordStart) byFirst[text[at].lowercaseChar()]?.firstNotNullOfOrNull { matchAt(text, at, it) } else null
        if (next == null) {
            at++
            continue
        }
        if (text.substring(next.start, next.end) != next.replacement) found += next
        at = next.end
    }
    return found
}

private fun matchAt(text: String, at: Int, rule: TermRule): TermMatch? {
    val heardEnd = endOf(rule.heard, text, at) ?: return null
    // 「디자인 → 디자인 시스템」 같은 규칙이 이미 바른 「디자인 시스템」을 또 늘리지 않게 한다.
    val end = endOf(rule.term, text, at)?.takeIf { it > heardEnd && text.substring(at, it) == rule.term } ?: heardEnd
    var tailEnd = end
    while (tailEnd < text.length && text[tailEnd].isLetterOrDigit()) tailEnd++
    val tail = text.substring(end, tailEnd)
    return TermMatch(at, end, rule.term, isWholeWord = isParticle(tail))
}

/** [text] 의 [at] 자리에서 [wanted] 가 시작하면 그 끝. 빈칸은 몇 개든 하나로 본다. */
private fun endOf(wanted: String, text: String, at: Int): Int? {
    var i = at
    var isAfterBlank = false
    for (char in wanted.trim()) {
        if (char.isWhitespace()) {
            if (isAfterBlank) continue
            val from = i
            while (i < text.length && text[i].isWhitespace()) i++
            if (i == from) return null
            isAfterBlank = true
        } else {
            if (i >= text.length || !text[i].equals(char, ignoreCase = true)) return null
            i++
            isAfterBlank = false
        }
    }
    return i
}

/** [matches] 는 [findTerms] 가 이 글에서 찾은 것 가운데 고른 것이다. */
fun replaceTerms(text: String, matches: List<TermMatch>): String = buildString {
    var from = 0
    for (match in matches.sortedBy { it.start }) {
        append(text, from, match.start).append(match.replacement)
        from = match.end
    }
    append(text, from, text.length)
}

/** 낱말의 [tail] 이 조사뿐이거나 비었다. 사람을 높이는 「님」 은 그 앞에 붙어 있어도 된다. */
internal fun isParticle(tail: String): Boolean = tail.removePrefix("님").let { it.isEmpty() || it in PARTICLES }

private val PARTICLES = (
    "이 가 은 는 을 를 의 에 도 만 와 과 랑 로 으로 이랑 하고 에서 에게 에게는 에게도 에게서 한테 한테는 한테도 한테서 께 께서 께서는 께서도 에는 에도 에서는 에서도 에서의 로는 으로는 로도 으로도 " +
        "로서 으로서 로써 으로써 부터 부터는 까지 까지는 까지도 처럼 보다 마다 조차 밖에 대로 만큼 이나 나 든 이든 라도 이라도 야 이야 요 이요 " +
        "라고 이라고 라는 이라는 란 이란 라서 이라서 예요 이에요 이고 이며 인데 이다 입니다 이죠 죠 인가요 였어요 이었어요 였습니다 이었습니다 들 들이 들은 들을 들의"
    ).split(' ').toSet()
