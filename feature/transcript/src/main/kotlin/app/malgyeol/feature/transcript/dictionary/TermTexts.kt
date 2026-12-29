package app.malgyeol.feature.transcript.dictionary

import android.content.res.Resources
import app.malgyeol.core.common.text.findText
import app.malgyeol.core.database.model.ImportResult
import app.malgyeol.core.database.model.PortableTerm
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TermRefusal
import app.malgyeol.core.database.model.toTermText
import app.malgyeol.core.inference.ListedWord
import app.malgyeol.feature.transcript.R

/** 한 줄에 하나씩 적은 단어를 나눈다. 쉼표나 탭 뒤는 발음이다. 같은 단어가 여러 줄이면 하나로 모은다. */
internal fun String.toPastedTerms(): List<PortableTerm> = lineSequence()
    .map { line -> line.split(*SEPARATORS).map { it.toTermText() } }
    .filter { it.first().isNotEmpty() }
    .groupBy({ it.first() }, { it.drop(1) })
    .map { (text, readings) -> PortableTerm(text, readings.flatten().filter(String::isNotEmpty).distinct(), folder = null) }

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
    TermRefusal.Reason.TOO_MANY_READINGS -> getString(R.string.dictionary_too_many_readings, ListedWord.MAX_READINGS)
    TermRefusal.Reason.FULL -> getString(R.string.dictionary_full, ListedWord.MAX_WORDS)
}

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
private const val LONGEST = 20

private fun String.shortened() = if (length > LONGEST) take(LONGEST) + "…" else this
