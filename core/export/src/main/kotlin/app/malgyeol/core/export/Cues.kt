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
 * 발화를 자막으로 나눈다. 한 자막은 두 줄, 한 줄은 한글 스무 자(로마자 마흔 자)까지다. 고친 말 한 덩어리처럼
 * 시각을 더 잘게 알 수 없는 글만 두 줄이나 7초를 넘길 수 있다.
 *
 * 시작 시각 순서로 나온다. 여럿이 함께 말한 곳은 자막의 시각도 실제로 겹친다.
 */
internal fun buildCues(document: ExportDocument, lines: LineReader): List<Cue> {
    val cues = document.utterances.flatMap { utterance ->
        val failure = lines.failure(utterance) ?: return@flatMap cuesOf(utterance, lines)
        listOf(Cue(utterance.startMillis, minOf(utterance.endMillis, utterance.startMillis + MAX_CUE_MILLIS), listOf(failure)))
    }.sortedBy { it.startMillis }
    return cues.mapIndexed { index, cue ->
        val nextStart = cues.getOrNull(index + 1)?.startMillis ?: Long.MAX_VALUE
        val wanted = cue.startMillis + MIN_CUE_MILLIS
        // 앞의 자막을 늘려서 없던 겹침을 만들지는 않는다. 길이가 0 인 자막은 규격에 없다.
        cue.copy(endMillis = maxOf(cue.endMillis, minOf(wanted, nextStart), cue.startMillis + 1))
    }
}

/**
 * 시각을 아는 토막 하나와 거기 붙은, 시각을 모르는 토막들. 자막은 이 안에서 나누지 않는다.
 *
 * 나누면 그 사이의 시각을 지어내야 한다. 그래서 길게 고쳐 쓴 말은 두 줄을 넘더라도 자막 하나에 다 담는다.
 */
private class Chunk(val time: ExportTime, val spans: List<ExportSpan>) {
    val words: List<String> = spans.flatMap { it.text.withoutControls().split(SPACES) }.filter(String::isNotEmpty)
}

private fun ExportUtterance.chunks(): List<Chunk> {
    val chunks = mutableListOf<Chunk>()
    var held = listOf<ExportSpan>()
    var time: ExportTime? = null
    for (span in spans) {
        if (span.time != null) {
            time?.let { chunks += Chunk(it, held); held = emptyList() }
            time = span.time
        }
        held = held + span
    }
    // 시각을 아는 토막이 없으면 발화의 처음과 끝밖에 모른다.
    chunks += Chunk(time ?: ExportTime(startMillis, endMillis), held)
    return chunks.filter { it.words.isNotEmpty() }
}

private fun cuesOf(utterance: ExportUtterance, lines: LineReader): List<Cue> {
    fun wrapped(chunks: List<Chunk>): List<String> =
        wrap(lines.speaker(utterance, chunks.flatMap { it.spans })?.let { "$it: " }.orEmpty(), chunks.flatMap { it.words })

    val cues = mutableListOf<Cue>()
    var held = mutableListOf<Chunk>()
    fun flush() {
        if (held.isNotEmpty()) cues += Cue(held.first().time.startMillis, held.maxOf { it.time.endMillis }, wrapped(held))
        held = mutableListOf()
    }
    for (chunk in utterance.chunks()) {
        val last = held.lastOrNull()
        if (last != null) {
            val hasPaused = chunk.time.startMillis - last.time.endMillis > PAUSE_MILLIS
            val isTooLong = chunk.time.endMillis - held.first().time.startMillis > MAX_CUE_MILLIS
            val isSentenceOver = last.words.last().last() in SENTENCE_ENDS && held.columns() >= FULL_ENOUGH_COLUMNS
            if (hasPaused || isTooLong || isSentenceOver || wrapped(held + chunk).size > MAX_LINES) flush()
        }
        held += chunk
    }
    flush()
    return cues
}

private fun List<Chunk>.columns(): Int = sumOf { chunk -> chunk.words.sumOf { it.columns() + 1 } }

/** 어절을 가르지 않고 줄을 바꾼다. 한 줄보다 긴 어절만 자른다. */
private fun wrap(prefix: String, words: List<String>): List<String> {
    val lines = mutableListOf(StringBuilder(prefix))
    for ((index, word) in words.withIndex()) for ((part, text) in word.cutTo(LINE_COLUMNS).withIndex()) {
        val space = if (part == 0 && index > 0 && lines.last().isNotEmpty()) " " else ""
        if (lines.last().isNotEmpty() && (lines.last().toString() + space + text).columns() > LINE_COLUMNS) {
            lines += StringBuilder(text)
        } else {
            lines.last().append(space).append(text)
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
