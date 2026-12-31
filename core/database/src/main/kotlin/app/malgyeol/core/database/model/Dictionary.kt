package app.malgyeol.core.database.model

import app.malgyeol.core.common.text.TermRule
import app.malgyeol.core.common.text.findTerms
import app.malgyeol.core.common.text.tidy
import app.malgyeol.core.inference.ListedWord
import app.malgyeol.core.inference.ListedWordCheck
import java.text.Normalizer

/**
 * 자주 쓰는 단어 하나. 쓰임은 둘이다.
 * - 새로 전사할 때 엔진이 받아 적은 글에서 [heard] 처럼 들린 곳을 [text] 로 적는다([listedFor]).
 * - 이미 전사한 글에서는 [heard] 로 적힌 곳을 찾아, 사람이 고르면 바꾼다([rulesFor]).
 *
 * @property heard 발음이거나 글에 잘못 적히는 말.
 * @property folderId 있으면 그 폴더의 녹음에만 쓴다.
 */
data class Term(val id: Long, val text: String, val heard: List<String>, val folderId: Long?)

/** 파일로 주고받거나 한꺼번에 붙여 넣는 단어. 폴더는 이름으로 적는다. */
data class PortableTerm(val text: String, val heard: List<String>, val folder: String?)

/** 단어장에 넣지 못한 까닭. */
data class TermRefusal(val reason: Reason, /** 받지 못한 말. 단어이거나 그 발음이다. */ val text: String) {
    enum class Reason {
        /** [ListedWord.MAX_BYTES] 를 넘는다. */
        TOO_LONG,

        /** 한글, 로마자, 숫자로 된 소리가 둘이 안 된다. */
        TOO_SHORT,

        /** 화살표가 들어 있다. 「A → B」 를 통째로 한 말로 들으면 어디에서도 찾지 못한다. */
        HAS_ARROW,

        /** 발음이 [ListedWord.MAX_READINGS] 개를 넘는다. */
        TOO_MANY_READINGS,

        /** 단어가 이미 [ListedWord.MAX_WORDS] 개다. */
        FULL,
    }
}

/** @property refusals 넣지 못한 단어와 발음. 발음만 받지 못했으면 단어는 나머지 발음과 함께 넣었다. */
data class ImportResult(val saved: Int, val refusals: List<TermRefusal>)

/** 단어장에 적는 꼴. 한글은 완성형(NFC)이고 낱말 사이는 빈칸 하나이며, 붙여 넣을 때 딸려 오는 안 보이는 글자가 없다. */
fun String.toTermText(): String = Normalizer.normalize(this, Normalizer.Form.NFC)
    .filterNot { !it.isWhitespace() && it.category in INVISIBLE }
    .tidy()

private val INVISIBLE = setOf(CharCategory.CONTROL, CharCategory.FORMAT)

// 자판이 「--」 를 긴 대시로 바꾸기도 하고, 그림 화살표에는 그림으로 그리라는 글자(FE0F)가 따라온다
private val ARROW = Regex("[-=\\u2010-\\u2015\\u2212]+[>\\uFF1E]|[→⇒➔➡➜⟶]\\uFE0F?")

/** 「잘못 적히는 말 → 바른 말」 처럼 적은 글을 화살표에서 나눈다. 화살표가 없으면 하나다. */
fun String.splitAtArrows(): List<String> = split(ARROW)

/** 이 말을 단어나 발음으로 받지 못하는 까닭. 받으면 null. */
internal fun ListedWordCheck.refusalOf(text: String): TermRefusal? = when {
    text.encodeToByteArray().size > ListedWord.MAX_BYTES -> TermRefusal(TermRefusal.Reason.TOO_LONG, text)
    ARROW in text -> TermRefusal(TermRefusal.Reason.HAS_ARROW, text)
    // 길이와 글자는 [toTermText] 와 위에서 보았다. 남은 규칙은 소리뿐이다.
    !isUsable(text) -> TermRefusal(TermRefusal.Reason.TOO_SHORT, text)
    else -> null
}

/** 이 폴더의 녹음에 쓰는 단어. 폴더에 정한 것이 먼저다. */
private fun List<Term>.usedIn(folderId: Long?): List<Term> =
    filter { it.folderId == null || it.folderId == folderId }.sortedBy { it.folderId == null }

/** 이 폴더의 녹음에 쓸 규칙. 같은 말에 규칙이 둘이면 폴더에 정한 것이 먼저다. */
fun List<Term>.rulesFor(folderId: Long?): List<TermRule> =
    usedIn(folderId).flatMap { term -> term.heard.map { TermRule(it, term.text) } }

/**
 * 글에서 고친 짝 [fix] 를 단어장에 넣을 꼴. 바른 말이 이미 있으면 그 단어의 맨 앞에 잘못 적힌 말만 더한다. 넣을 것이 아니면 null.
 *
 * 단어장에 있는 말을 바꾸게 되는 짝은 넣지 않는다. 이미 있는 짝이거나, 다른 말로 정해 둔 것을 그 자리에서만 고친 것이다.
 */
internal fun List<Term>.draftOf(fix: TermRule, folderId: Long?, check: ListedWordCheck): Term? {
    val heard = fix.heard.toTermText()
    val text = fix.term.toTermText()
    val used = usedIn(folderId)
    fun isPartOf(listed: String) = findTerms(listed, listOf(TermRule(heard, text))).any { it.isWholeWord }
    if (used.any { term -> isPartOf(term.text) || (term.heard + term.text).any { it.asHeard() == heard.asHeard() } }) return null
    if (listOf(heard, text).any { check.refusalOf(it) != null }) return null
    val listed = used.find { it.text.asHeard() == text.asHeard() } ?: return Term(id = 0, text, listOf(heard), folderId = null)
    return listed.copy(heard = listOf(heard) + listed.heard).takeIf { it.heard.size <= ListedWord.MAX_READINGS }
}

/** 전사할 때 이 단어나 발음 가운데 하나가 쓰이지 않는 까닭. 모두 쓰이면 null. 지금의 규칙이 없던 때에 넣은 것에만 있다. */
internal fun Term.whyUnlisted(check: ListedWordCheck): TermRefusal? = (listOf(text) + heard).firstNotNullOfOrNull(check::refusalOf)
    ?: TermRefusal(TermRefusal.Reason.TOO_MANY_READINGS, text).takeIf { heard.size > ListedWord.MAX_READINGS }

/**
 * 이 폴더의 녹음을 받아 적을 때 엔진에 줄 단어. 지금의 규칙이 없던 때에 넣어 받지 않는 것은 뺀다([whyUnlisted]).
 *
 * 엔진은 목록의 차례를 보지 않는다. 폴더에 정한 단어나 발음과 같은 말은 모든 녹음에 쓰는 쪽에서 빼야 폴더의 것이 이긴다.
 */
internal fun List<Term>.listedFor(folderId: Long?, check: ListedWordCheck): List<ListedWord> {
    fun usable(text: String) = check.refusalOf(text) == null
    val (own, shared) = usedIn(folderId).partition { it.folderId != null }
    val ownTexts = own.map { it.text }.toSet()
    val claimed = own.flatMap { it.heard + it.text }.map(String::asHeard).toSet()
    val rest = shared.filter { it.text in ownTexts || it.text.asHeard() !in claimed }
        .map { term -> term.copy(heard = term.heard.filter { it.asHeard() !in claimed }) }
    return (own + rest).groupBy({ it.text }, { it.heard })
        .filterKeys(::usable)
        .map { (text, heard) -> ListedWord(text, heard.flatten().distinct().filter(::usable).take(ListedWord.MAX_READINGS)) }
        .take(ListedWord.MAX_WORDS)
}

/** 엔진은 띄어쓰기와 대소문자를 가리지 않고 듣는다. */
private fun String.asHeard() = filterNot(Char::isWhitespace).lowercase()
