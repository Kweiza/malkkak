package app.malgyeol.feature.transcript.dictionary

import android.content.res.Resources
import app.malgyeol.core.common.text.findText
import app.malgyeol.core.database.model.ImportResult
import app.malgyeol.core.database.model.PortableTerm
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TermRefusal
import app.malgyeol.core.database.model.splitAtArrows
import app.malgyeol.core.database.model.toTermText
import app.malgyeol.core.inference.ListedWord
import app.malgyeol.feature.transcript.R

/**
 * 한 줄에 하나씩 적은 단어를 나눈다. 쉼표나 탭 뒤는 발음이다. 「A → B」 는 단어 B 와 발음 A 다([toArrowTerm]).
 * 같은 단어가 여러 줄이면 하나로 모은다.
 */
internal fun String.toPastedTerms(): List<PortableTerm> = lineSequence()
    .map { line -> line.toArrowTerm() ?: line.toFields().let { PortableTerm(it.first(), it.drop(1), folder = null) } }
    .filter { it.text.isNotEmpty() }
    .groupBy({ it.text }, { it.heard })
    .map { (text, readings) -> PortableTerm(text, readings.flatten().filter(String::isNotEmpty).distinct(), folder = null) }

/** 「A → B」 로 적은 줄: A 라고 적히면 B 로 적는다. 화살표가 없거나 B 를 적지 않았으면 null. */
internal fun String.toArrowTerm(): PortableTerm? {
    val sides = splitAtArrows()
    val right = sides.last().toFields()
    if (sides.size == 1 || right.first().isEmpty()) return null
    val heard = sides.dropLast(1).flatMap { it.toFields() } + right.drop(1)
    return PortableTerm(right.first(), heard.filter(String::isNotEmpty).distinct(), folder = null)
}

/** 단어 칸에 「A → B」 로 적었으면 단어 B 와 발음 A 로 나눈 것. 아니면 null. */
internal fun Term.splitAtArrow(): Term? = text.toArrowTerm()?.let { copy(text = it.text, heard = (it.heard + heard).distinct()) }

private fun String.toFields(): List<String> = split(*SEPARATORS).map { it.toTermText() }

/** [toPastedTerms] 의 반대. 넣지 못한 [refusals] 만 다시 고쳐 넣을 수 있게 남긴다. */
internal fun List<PortableTerm>.refusedText(refusals: List<TermRefusal>): String {
    val refused = refusals.map { it.text }.toSet()
    return mapNotNull { term ->
        val readings = if (term.text in refused) term.heard else term.heard.filter(refused::contains).ifEmpty { return@mapNotNull null }
        (listOf(term.text) + readings).joinToString(", ")
    }.joinToString("\n")
}

private val SEPARATORS = charArrayOf(',', '，', '、', '\t')

internal fun List<Term>.matching(query: String): List<Term> =
    if (query.isBlank()) this else filter { term -> (term.heard + term.text).any { findText(it, query).isNotEmpty() } }

/** 로마자로 적는 낱말은 철자만으로 소리를 알기 어렵다. 대문자 약어(GPU)는 글자 이름으로 읽으므로 발음이 없어도 된다. */
internal fun String.needsReading(): Boolean = any { it in 'a'..'z' }

internal fun Resources.whyRefused(reason: TermRefusal.Reason): String = when (reason) {
    TermRefusal.Reason.TOO_LONG -> getString(R.string.dictionary_too_long)
    TermRefusal.Reason.TOO_SHORT -> getString(R.string.dictionary_too_short)
    TermRefusal.Reason.HAS_ARROW -> getString(R.string.dictionary_has_arrow)
    TermRefusal.Reason.TOO_MANY_READINGS -> getString(R.string.dictionary_too_many_readings, ListedWord.MAX_READINGS)
    TermRefusal.Reason.FULL -> getString(R.string.dictionary_full, ListedWord.MAX_WORDS)
}

/** 「A → B」 로 적은 줄을 어떻게 알아들었는지. 그렇게 적은 줄이 없으면 null. */
internal fun Resources.arrowText(pasted: String): String? {
    val effects = pasted.lineSequence().mapNotNull { it.toArrowTerm() }.filter { it.heard.isNotEmpty() }
        .map { effectText(it.heard.first(), it.text) }.distinct().toList()
    val shown = effects.take(FEW_LINES).joinToString("\n").ifEmpty { return null }
    return if (effects.size > FEW_LINES) getString(R.string.dictionary_effects_more, shown, effects.size - FEW_LINES) else shown
}

/** 이 발음을 적어 두면 글이 어떻게 달라지는지. */
internal fun Resources.effectText(heard: String, text: String): String =
    getString(R.string.dictionary_heard_effect, heard.trim().shortened(), text.trim().shortened())

/** 글에서 방금 고친 말을 앞으로도 그렇게 적을지. */
internal fun Resources.offerText(draft: Term): String =
    getString(R.string.dictionary_offer, draft.heard.first().shortened(), draft.text.shortened())

/** 무엇을 왜 넣지 못했는지. */
internal fun Resources.refusalText(refusal: TermRefusal): String = refusalText(refusal.reason, listOf(refusal.text))

private fun Resources.refusalText(reason: TermRefusal.Reason, texts: List<String>): String {
    val shown = texts.take(FEW).joinToString(", ") { getString(R.string.dictionary_refused_one, it.shortened()) }
    val names = if (texts.size > FEW) getString(R.string.dictionary_refused_more, shown, texts.size - FEW) else shown
    return getString(R.string.dictionary_refused_why, names, whyRefused(reason))
}

/** 한꺼번에 넣은 결과. 넣지 못한 것은 까닭마다 모아 적는다. [isKept] 이면 그것을 붙여 넣는 칸에 남겨 두었다. */
internal fun Resources.importText(result: ImportResult, isKept: Boolean): String = buildList {
    if (result.saved > 0) add(getString(R.string.dictionary_imported_body))
    if (result.refusals.isNotEmpty()) {
        val reasons = result.refusals.groupBy { it.reason }.map { (reason, refusals) -> refusalText(reason, refusals.map { it.text }.distinct()) }
        add((listOf(getString(R.string.dictionary_refused)) + reasons).joinToString("\n"))
        if (isKept) add(getString(R.string.dictionary_refused_kept))
    }
}.joinToString("\n\n")

private const val FEW = 3
private const val FEW_LINES = 2
private const val LONGEST = 20

private fun String.shortened() = if (length > LONGEST) take(LONGEST) + "…" else this
