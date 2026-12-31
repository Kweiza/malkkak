package app.malgyeol.core.common.text

/**
 * 사람이 [before] 를 [after] 로 고친 자리에서 뽑은 짝. 잘못 적힌 말과 고친 말이고, 조사는 뗀다.
 *
 * 이름이나 용어를 바로잡은 것으로 볼 수 있는 자리만 차례대로 낸다. 문장을 다시 썼거나 조사, 띄어쓰기, 문장부호, 숫자만 바꾼 것과
 * 풀이말을 고친 것은 뺀다.
 */
fun termsFixed(before: String, after: String): List<TermRule> {
    val old = before.wordsSaid()
    val new = after.wordsSaid()
    val (kept, changed) = diffWords(old.map(String::bare), new.map(String::bare), ::isSameButParticle).partition { it.isSame }
    fun count(blocks: List<DiffBlock>) = blocks.sumOf { it.beforeEnd - it.beforeStart }
    if (count(changed) > maxOf(count(kept), FEW_WORDS)) return emptyList()
    return changed.flatMap { block ->
        val heard = old.subList(block.beforeStart, block.beforeEnd).phrases()
        val terms = new.subList(block.afterStart, block.afterEnd).phrases()
        if (heard.size == terms.size) heard.zip(terms, ::termFixed).filterNotNull() else emptyList()
    }.filterNot { it.isPredicate(isLineChanged = kept.isEmpty()) }.distinct()
}

/** 군말은 뺀다. 이름을 고치면서 앞의 「음」 을 지우면 그것까지 짝에 들어간다. */
private fun String.wordsSaid(): List<String> = toWords().filterNot { it.bare() in FILLERS }

private fun termFixed(heardWords: List<String>, termWords: List<String>): TermRule? {
    if (maxOf(heardWords.size, termWords.size) > MOST_WORDS) return null
    return withoutParticles(heardWords.joinToString(" ").bare(), termWords.joinToString(" ").bare()).takeIf { (heard, term) ->
        // 한 글자는 다른 말에도 흔하다.
        minOf(heard.length, term.length) > 1 && heard.filter(Char::isLetter) != term.filter(Char::isLetter) && !heard.isNumber() && !term.isNumber()
    }
}

/** 「300만」, 「15일」. 「5G」 처럼 로마자가 섞이면 이름일 수 있다. */
private fun String.isNumber() = first().isDigit() && none { it in 'a'..'z' || it in 'A'..'Z' }

/** 양쪽이 말끝이면 풀이말을 고친 것이다. 줄이 다 바뀌었으면 한쪽만 말끝이어도 다시 쓴 것으로 본다. */
private fun TermRule.isPredicate(isLineChanged: Boolean): Boolean =
    listOf(heard, term).count { said -> ENDINGS.any(said::endsWith) } >= if (isLineChanged) 1 else 2

/** 조사와 문장부호에서 끊는다. 잇달아 고친 이름 둘을 한 말로 묶지 않는다. */
private fun List<String>.phrases(): List<List<String>> {
    val ends = indices.filter { i ->
        val word = this[i].bare()
        i == lastIndex || !this[i].endsWith(word) || word.particleStarts().any { word.isParticleSure(it) }
    }
    return ends.mapIndexed { i, end -> subList(if (i == 0) 0 else ends[i - 1] + 1, end + 1) }
}

/** 말에 붙은 문장부호를 뗀다. 「C++」, 「.NET」 의 것은 이름의 일부다. */
private fun String.bare(): String = BARE.find(this)?.value.orEmpty()

/** 고친 쪽의 조사는 받침에 맞아야 한다. 「김하나 → 김하은」 은 조사를 바꾼 것이 아니다. */
private fun isSameButParticle(before: String, after: String): Boolean = before == after ||
    (1..before.commonPrefixWith(after).length).any { isParticle(before.substring(it)) && isParticle(after.substring(it)) && after.fitsAt(it) }

/** 양쪽 끝의 조사를 뗀다. 이름도 조사와 같은 글자로 끝날 수 있어(이정은, 김미나) 두 말을 견주어 정한다. */
private fun withoutParticles(said: String, written: String): TermRule {
    val ofSaid = said.particleStarts()
    val ofWritten = written.particleStarts()
    // 같은 조사는 함께 뗀다. 한쪽에서만 떼면 다른 쪽에 조사가 남는다.
    for (s in ofSaid) for (w in ofWritten) {
        val isSame = kindOf(said.substring(s)) == kindOf(written.substring(w))
        if (isSame && (said.isParticleSure(s) || written.isParticleSure(w))) return TermRule(said.take(s), written.take(w))
    }
    val s = ofSaid.firstOrNull { said.isParticleSure(it) }
    val w = ofWritten.firstOrNull { written.isParticleSure(it) }
    if (s != null && w != null) return TermRule(said.take(s), written.take(w))
    // 한쪽에만 있으면 더 조심한다. 나머지가 다른 쪽의 앞부분이면 조사로 보인 그 글자를 고친 것이다: 대시보도 → 대시보드
    val heard = said.take(s?.takeIf { said.isParticleSure(it, isAlone = true) } ?: said.length)
    val term = written.take(w?.takeIf { written.isParticleSure(it, isAlone = true) } ?: written.length)
    return if (written.startsWith(heard) || said.startsWith(term)) TermRule(said, written) else TermRule(heard, term)
}

/** 조사로 볼 수 있는 끝이 시작하는 자리. 긴 조사가 먼저다. */
private fun String.particleStarts(): List<Int> =
    (1 until length).filter { at -> substring(at).let { isParticle(it) && it !in DOUBTFUL } && fitsAt(at) }

/** [at] 부터가 이름의 끝이 아니라 조사인 것이 분명한가. [isAlone] 은 고친 앞뒤 가운데 한쪽에만 조사가 보인다는 뜻이다. */
private fun String.isParticleSure(at: Int, isAlone: Boolean = false): Boolean {
    if (this[at - 1] !in HANGUL) return true
    val tail = substring(at)
    if (isAlone && tail in NAME_ENDS) return false
    return at >= SURE_LENGTH || tail !in BRIEF && !(isAlone && tail.length == 1)
}

/** 받침에 따라 꼴이 갈리는 것을 하나로 본다: 은과 는, 으로와 로. */
private fun kindOf(tail: String): String = when (tail) {
    "은" -> "는"
    "이" -> "가"
    "을" -> "를"
    "과" -> "와"
    else -> tail.removePrefix("으").let { if (it.length > 1 && it.startsWith("이") && isParticle(it.drop(1))) it.drop(1) else it }
}

/** [at] 부터가 조사일 때, 앞말의 받침에 맞는 꼴인가. 「이다」, 「이라고」 는 받침이 없어도 온다. */
private fun String.fitsAt(at: Int): Boolean {
    val last = this[at - 1]
    if (at == length || last !in HANGUL) return true
    val coda = (last - HANGUL.first) % CODAS
    return when (this[at]) {
        '은', '을', '과' -> coda != 0
        '이' -> coda != 0 || at < lastIndex && this[at + 1] !in "랑나"
        '으' -> coda != 0 && coda != RIEUL
        '로' -> coda == 0 || coda == RIEUL
        '는', '를', '와', '가', '랑', '나', '야', '라', '예', '였' -> coda == 0
        else -> true
    }
}

/** 이만큼은 다 바뀌어도 문장을 다시 쓴 것으로 보지 않는다. 「네, 유남국장이요.」 처럼 짧은 줄이 있다. */
private const val FEW_WORDS = 2

/** 이름 하나가 넘지 않는 낱말 수. */
private const val MOST_WORDS = 3

/** 이보다 짧은 한글 뒤의 [BRIEF] 는 이름의 끝이기 쉽다: 이정은, 김미나, 이소라는. */
private const val SURE_LENGTH = 3
private val BRIEF = setOf("은", "도", "만", "로", "나", "야", "대로", "라는", "라고", "라도", "라서")

/** 긴 이름도 이렇게 끝난다. 다른 쪽에 같은 조사가 없으면 떼지 않는다: 텐서플로, 네이버 지도, 주간회의. */
private val NAME_ENDS = setOf("도", "만", "로", "나", "야", "대로", "와", "과", "의")

/** 조사보다 낱말이나 풀이말의 끝일 때가 많다: 포트란, 있어요. */
private val DOUBTFUL = setOf("란", "든", "요", "죠")
private val ENDINGS = listOf("다", "요", "죠", "까", "고", "면", "는", "던", "는데", "지만", "면서", "려고", "어서", "아서", "해서")
private val FILLERS = setOf("음", "어", "아", "그", "저", "뭐", "막", "좀", "네", "예", "이제")
private val BARE = Regex("""(\.(?=[A-Za-z]))?[\p{L}\p{N}](.*[\p{L}\p{N}+#%])?""")
private val HANGUL = '가'..'힣'
private const val CODAS = 28
private const val RIEUL = 8
