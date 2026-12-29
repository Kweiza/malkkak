package app.malgyeol.core.export

/** 화면에 한 번 뜨는 자막. 줄은 이미 나뉘어 있고 비어 있지 않다. */
internal data class Cue(val startMillis: Long, val endMillis: Long, val lines: List<String>)

private const val LINE_COLUMNS = 40
private const val MAX_LINES = 2
private const val MAX_CUE_MILLIS = 7_000L

/** 이보다 오래 쉬면 자막을 새로 시작한다. */
private const val PAUSE_MILLIS = 1_500L

/** 뒤에 자리가 있으면 이만큼은 보여 준다. */
private const val MIN_CUE_MILLIS = 1_000L

/** 자리가 없어도 이만큼은 보여 준다. */
private const val SHORTEST_CUE_MILLIS = 500L

/** 문장이 끝났고 이만큼 찼으면 다음 문장은 새 자막에 둔다. */
private const val FULL_ENOUGH_COLUMNS = 28

private const val SENTENCE_ENDS = ".?!。？！…"

/**
 * 발화를 자막으로 나눈다. 한 자막은 두 줄, 한 줄은 한글 스무 자(로마자 마흔 자)까지다.
 *
 * 시작 시각 순서로 나온다. 여럿이 함께 말한 곳은 자막의 시각도 실제로 겹친다.
 */
internal fun buildCues(document: ExportDocument, lines: LineReader): List<Cue> {
    val cues = document.utterances.flatMap { utterance ->
        val failure = lines.failure(utterance)
        val text = lines.text(utterance)
        when {
            failure != null -> listOf(
                Cue(utterance.startMillis, minOf(utterance.endMillis, utterance.startMillis + MAX_CUE_MILLIS), listOf(failure)),
            )
            text.isEmpty() -> emptyList()
            else -> cuesOf(utterance, text, lines)
        }
    }.sortedBy { it.startMillis }
    return cues.mapIndexed { index, cue ->
        val nextStart = cues.getOrNull(index + 1)?.startMillis ?: Long.MAX_VALUE
        val wanted = cue.startMillis + MIN_CUE_MILLIS
        // 앞의 자막을 늘려서 없던 겹침을 만들지는 않는다. 길이가 0 인 자막은 규격에 없다.
        cue.copy(endMillis = maxOf(cue.endMillis, minOf(wanted, nextStart), cue.startMillis + 1))
    }
}

private fun cuesOf(utterance: ExportUtterance, text: String, lines: LineReader): List<Cue> {
    fun wrapped(tokens: List<TimedToken>): List<String> {
        // 고친 말이 섞이면 어느 단어가 불확실했는지 알 수 없다. 그때는 발화 전체의 것을 밝힌다.
        val words = tokens.map { it.word }.takeIf { null !in it }?.filterNotNull() ?: utterance.words
        return wrap(lines.speaker(utterance, words)?.let { "$it: " }.orEmpty(), tokens)
    }
    val cues = mutableListOf<Cue>()
    var held = mutableListOf<TimedToken>()
    fun flush() {
        if (held.isNotEmpty()) cues += Cue(held.first().startMillis, held.last().endMillis, wrapped(held))
        held = mutableListOf()
    }
    for (token in utterance.timedTokens(text).flatMap { it.fitting(LINE_COLUMNS) }) {
        val last = held.lastOrNull()
        if (last != null) {
            val hasPaused = token.startMillis - last.endMillis > PAUSE_MILLIS
            val isTooLong = token.endMillis - held.first().startMillis > MAX_CUE_MILLIS
            val isSentenceOver = last.text.last() in SENTENCE_ENDS && held.columns() >= FULL_ENOUGH_COLUMNS
            if (hasPaused || isTooLong || isSentenceOver || wrapped(held + token).size > MAX_LINES) flush()
        }
        held += token
    }
    flush()
    return cues
}

private fun List<TimedToken>.columns(): Int = sumOf { it.text.columns() + 1 }

/** 어절을 가르지 않고 줄을 바꾼다. */
private fun wrap(prefix: String, tokens: List<TimedToken>): List<String> {
    val lines = mutableListOf(StringBuilder(prefix))
    for ((index, token) in tokens.withIndex()) {
        val space = if (token.spaceBefore && index > 0 && lines.last().isNotEmpty()) " " else ""
        if (lines.last().isNotEmpty() && (lines.last().toString() + space + token.text).columns() > LINE_COLUMNS) {
            lines += StringBuilder(token.text)
        } else {
            lines.last().append(space).append(token.text)
        }
    }
    return lines.map { it.toString().trim() }
}

/**
 * 겹치는 자막을 차례로 세운다.
 *
 * SRT 를 읽는 프로그램은 겹친 자막을 버리거나 순서를 섞는 일이 많다. 앞 자막을 다음 것이 시작할 때 끝내고,
 * 그러면 읽을 수 없게 짧아지는 곳만 다음 자막을 조금 늦춘다.
 */
internal fun List<Cue>.inSingleFile(): List<Cue> {
    var free = 0L
    return mapIndexed { index, cue ->
        val start = maxOf(cue.startMillis, free)
        val shortest = start + SHORTEST_CUE_MILLIS
        val nextStart = getOrNull(index + 1)?.startMillis ?: Long.MAX_VALUE
        // 밀리지 않은 짧은 자막은 짧은 그대로 둔다.
        val end = if (start == cue.startMillis && cue.endMillis <= nextStart) cue.endMillis
        else maxOf(minOf(cue.endMillis, nextStart), shortest)
        free = end
        cue.copy(startMillis = start, endMillis = end)
    }
}
