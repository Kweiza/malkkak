package app.malgyeol.core.export

/** SubRip. 규격 문서가 없어 원래 프로그램이 쓰던 꼴(1 부터 번호, 쉼표, CRLF)을 따른다. */
internal fun renderSrt(cues: List<Cue>): String = cues.inSingleFile().withIndex().joinToString("") { (index, cue) ->
    val time = "${subtitleClock(cue.startMillis, ',')} --> ${subtitleClock(cue.endMillis, ',')}"
    (listOf("${index + 1}", time) + cue.lines.map(String::withoutSrtTags)).joinToString("\r\n", postfix = "\r\n\r\n")
}

/** WebVTT(https://www.w3.org/TR/webvtt1/). 겹친 자막이 허용되므로 시각을 바꾸지 않는다. */
internal fun renderVtt(cues: List<Cue>): String = buildString {
    append("WEBVTT\n")
    for (cue in cues) {
        append('\n')
        append(subtitleClock(cue.startMillis, '.')).append(" --> ").append(subtitleClock(cue.endMillis, '.')).append('\n')
        cue.lines.forEach { append(it.escapeVtt()).append('\n') }
    }
}

private fun String.escapeVtt() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private val SRT_TAG = Regex("""<(?=[/A-Za-z])|\{(?=\\)""")

/**
 * SRT 에는 글자를 글자로 읽으라는 표시가 없다. 서식으로 읽혀 사라질 괄호와 시각 줄로 읽힐 화살표만
 * 같은 모양의 전각 글자로 바꾼다.
 */
private fun String.withoutSrtTags() =
    replace(SRT_TAG) { if (it.value == "<") "＜" else "｛" }.replace("-->", "--＞")
