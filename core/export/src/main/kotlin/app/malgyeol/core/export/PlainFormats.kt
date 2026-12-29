package app.malgyeol.core.export

internal fun renderText(document: ExportDocument, options: ExportOptions, lines: LineReader): String = buildString {
    val clock = ReadingClock.of(document)
    append(document.title.withoutControls().toSingleLine()).append('\n')
    append(lines.details(document)).append('\n')
    for (entry in document.timeline) {
        val line = when (entry) {
            is ExportUtterance -> listOfNotNull(lines.speaker(entry), lines.said(entry) ?: continue).joinToString(": ")
            is ExportMark -> listOfNotNull("(${lines.kind(entry)})", lines.memo(entry)).joinToString(" ")
        }
        append('\n')
        if (options.includeTimestamps) append('[').append(clock.text(entry.startMillis)).append("] ")
        append(line).append('\n')
    }
}

internal fun renderMarkdown(document: ExportDocument, options: ExportOptions, lines: LineReader): String = buildString {
    val clock = ReadingClock.of(document)
    fun block(name: String?, entry: ExportEntry, text: String?): String {
        val heading = listOfNotNull(
            name?.let { "**${it.escapeMarkdown()}**" },
            "`${clock.text(entry.startMillis)}`".takeIf { options.includeTimestamps },
        )
        return listOfNotNull(heading.joinToString(" ").ifEmpty { null }, text?.toMarkdownParagraph()).joinToString("\n\n")
    }
    append("# ").append(document.title.withoutControls().toSingleLine().escapeMarkdown()).append("\n\n")
    append(lines.details(document).escapeMarkdown()).append('\n')
    for (entry in document.timeline) {
        val block = when (entry) {
            is ExportUtterance -> block(lines.speaker(entry), entry, lines.said(entry) ?: continue)
            // 인용으로 적어 말한 글과 섞여 보이지 않게 한다.
            is ExportMark -> block(lines.kind(entry), entry, lines.memo(entry)).lines().joinToString("\n") { "> $it".trimEnd() }
        }
        append('\n').append(block).append('\n')
    }
}

/** 발화의 글. 전사하지 못한 구간이면 그렇다는 말이고, 적을 것이 없으면 null. */
private fun LineReader.said(utterance: ExportUtterance): String? = failure(utterance) ?: text(utterance).ifEmpty { null }

/** 줄 끝의 역슬래시는 문단을 나누지 않고 줄만 바꾼다(CommonMark). */
private fun String.toMarkdownParagraph(): String =
    lines().filter(String::isNotBlank).joinToString("\\\n") { it.trim().escapeMarkdown() }

private val MARKDOWN_MARKS = Regex("""[\\`*_\[\]<>|~&]""")
private val MARKDOWN_LINE_START = Regex("""^(#{1,6}(?=\s|$)|[-+=]|\d{1,9}[.)](?=\s|$))""")

/** 말이 서식으로 읽히지 않게 한다. 줄 첫머리에서만 뜻이 있는 표시는 첫머리에서만 막는다. */
internal fun String.escapeMarkdown(): String =
    replace(MARKDOWN_MARKS) { "\\${it.value}" }
        .replace(MARKDOWN_LINE_START) { "${it.value.dropLast(1)}\\${it.value.last()}" }
