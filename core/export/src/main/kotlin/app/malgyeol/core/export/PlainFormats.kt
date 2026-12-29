package app.malgyeol.core.export

internal fun renderText(document: ExportDocument, options: ExportOptions, lines: LineReader): String = buildString {
    val clock = ReadingClock.of(document)
    append(document.title.withoutControls().toSingleLine()).append('\n')
    append(lines.details(document)).append('\n')
    for (utterance in document.utterances) {
        val text = lines.failure(utterance) ?: lines.text(utterance).ifEmpty { continue }
        append('\n')
        if (options.includeTimestamps) append('[').append(clock.text(utterance.startMillis)).append("] ")
        lines.speaker(utterance)?.let { append(it).append(": ") }
        append(text).append('\n')
    }
}

internal fun renderMarkdown(document: ExportDocument, options: ExportOptions, lines: LineReader): String = buildString {
    val clock = ReadingClock.of(document)
    append("# ").append(document.title.withoutControls().toSingleLine().escapeMarkdown()).append("\n\n")
    append(lines.details(document).escapeMarkdown()).append('\n')
    for (utterance in document.utterances) {
        val text = lines.failure(utterance) ?: lines.text(utterance).ifEmpty { continue }
        val heading = listOfNotNull(
            lines.speaker(utterance)?.let { "**${it.escapeMarkdown()}**" },
            "`${clock.text(utterance.startMillis)}`".takeIf { options.includeTimestamps },
        )
        append('\n')
        if (heading.isNotEmpty()) append(heading.joinToString(" ")).append("\n\n")
        // 줄 끝의 역슬래시는 문단을 나누지 않고 줄만 바꾼다(CommonMark).
        append(text.lines().filter(String::isNotBlank).joinToString("\\\n") { it.trim().escapeMarkdown() }).append('\n')
    }
}

private val MARKDOWN_MARKS = Regex("""[\\`*_\[\]<>|~&]""")
private val MARKDOWN_LINE_START = Regex("""^(#{1,6}(?=\s|$)|[-+=]|\d{1,9}[.)](?=\s|$))""")

/** 말이 서식으로 읽히지 않게 한다. 줄 첫머리에서만 뜻이 있는 표시는 첫머리에서만 막는다. */
internal fun String.escapeMarkdown(): String =
    replace(MARKDOWN_MARKS) { "\\${it.value}" }
        .replace(MARKDOWN_LINE_START) { "${it.value.dropLast(1)}\\${it.value.last()}" }
