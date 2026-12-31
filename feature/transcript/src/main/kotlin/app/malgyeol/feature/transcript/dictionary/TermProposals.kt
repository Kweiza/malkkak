package app.malgyeol.feature.transcript.dictionary

import app.malgyeol.core.common.text.TermMatch
import app.malgyeol.core.common.text.TermRule
import app.malgyeol.core.common.text.findTerms
import app.malgyeol.core.common.text.replaceTerms
import app.malgyeol.core.common.text.termsFixed
import app.malgyeol.core.database.model.LinePlace
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.database.model.TranscriptLine

/** 이미 전사한 글에서 단어로 바꿀 수 있는 자리 하나. 사람이 고르기 전에는 아무것도 바뀌지 않는다. */
internal data class TermProposal(val line: TranscriptLine, val match: TermMatch) {
    /** 앞뒤 말과 함께 보여 줄 글. */
    val before: String get() = line.text.substring((match.start - CONTEXT).coerceAtLeast(0), match.start).withEllipsis(match.start > CONTEXT, isHead = true)
    val matched: String get() = line.text.substring(match.start, match.end)
    val after: String
        get() = line.text.substring(match.end, (match.end + CONTEXT).coerceAtMost(line.text.length))
            .withEllipsis(match.end + CONTEXT < line.text.length, isHead = false)

    private fun String.withEllipsis(isCut: Boolean, isHead: Boolean) = if (!isCut) this else if (isHead) "…$this" else "$this…"

    private companion object {
        const val CONTEXT = 18
    }
}

/** 받아 적을 때 이미 바꾼 자리와, 사람이 거기서 되돌린 자리는 뺀다. 두 번 바꾸거나 되돌린 것을 다시 권하지 않는다. */
internal fun List<TranscriptLine>.proposals(rules: List<TermRule>): List<TermProposal> =
    if (rules.isEmpty()) emptyList()
    else filter { it.isEditable }.flatMap { line ->
        findTerms(line.text, rules)
            .filter { match -> line.changes.none { match.start < it.end && it.start < match.end } }
            .map { TermProposal(line, it) }
    }

/** 고른 자리를 줄마다 모아 바꾼 글을 만든다. */
internal fun Collection<TermProposal>.toChanges(): List<TextChange> = groupBy { it.line }.map { (line, chosen) ->
    TextChange(LinePlace(line.id, line.startMillis), line.text, replaceTerms(line.text, chosen.map { it.match }))
}

/**
 * 이 줄을 [edited] 로 고치면서 이번에 바로잡은 말. 잘못 적힌 말은 언제나 원문에서 뽑는다. 두 번에 걸쳐 고쳤으면 가운데 글은 엔진이 적은 것이 아니다.
 */
internal fun TranscriptLine.newlyFixed(edited: String): List<TermRule> = termsFixed(originalText, edited) - termsFixed(originalText, text).toSet()
