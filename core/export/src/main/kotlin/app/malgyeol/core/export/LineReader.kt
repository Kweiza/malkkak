package app.malgyeol.core.export

/** 고른 옵션대로 발화 하나를 읽는다. 사람이 읽는 네 형식이 화자와 글을 똑같이 적게 한다. */
internal class LineReader(private val options: ExportOptions, private val labels: ExportLabels) {
    fun details(document: ExportDocument): String = labels.details(document.startedAt, document.durationMillis)

    /**
     * 화자를 적지 않기로 했거나 나누지 않았으면 null. 확실하지 않은 것은 이름 옆에 반드시 밝힌다.
     *
     * @param words 이름 옆의 말이 가리킬 단어. 발화를 나눠 적을 때는 그 조각에 든 것만 준다.
     */
    fun speaker(utterance: ExportUtterance, words: List<ExportWord> = utterance.words): String? {
        if (!options.includeSpeakers || failure(utterance) != null) return null
        val speaker = utterance.speaker
        val name = when (speaker) {
            ExportSpeaker.NotSeparated -> return null
            ExportSpeaker.Unknown -> labels.unknownSpeaker
            is ExportSpeaker.Person -> speaker.label(options, labels)
        }
        val notes = listOfNotNull(
            when {
                speaker !is ExportSpeaker.Person -> null
                speaker.isUncertain -> labels.uncertain
                words.any { it.isSpeakerUncertain } -> labels.partlyUncertain
                else -> null
            },
            labels.overlapped.takeIf { words.any(ExportWord::isOverlapped) },
        )
        return if (notes.isEmpty()) name else "$name (${notes.joinToString(", ")})"
    }

    /** 빈 글이면 빈 문자열. 줄바꿈은 남긴다. */
    fun text(utterance: ExportUtterance): String = utterance.textIn(options.version).withoutControls()

    /** 글 대신 적을 말. 전사하지 못한 구간이 아니거나 사람이 글을 채웠으면 null. */
    fun failure(utterance: ExportUtterance): String? =
        "(${labels.failed})".takeIf { utterance.isFailed && text(utterance).isEmpty() }

    private fun ExportSpeaker.Person.label(options: ExportOptions, labels: ExportLabels): String =
        shownName(options) ?: labels.speaker(number)
}

/** 이름을 적기로 했고 이름이 있을 때만. */
internal fun ExportSpeaker.Person.shownName(options: ExportOptions): String? =
    name?.takeIf { options.includeSpeakerNames }?.withoutControls()?.toSingleLine()?.ifEmpty { null }

internal fun ExportUtterance.textIn(version: TextVersion): String = when (version) {
    TextVersion.ORIGINAL -> originalText
    TextVersion.EDITED -> editedText ?: originalText
}

private val LINE_BREAKS = Regex("\r\n|[\r\u0085\u2028\u2029]")
private val SPACES = Regex("\\s+")

/** 줄바꿈을 `\n` 하나로 맞추고, 파일을 깨뜨리는 제어 문자를 뺀다. */
internal fun String.withoutControls(): String =
    replace(LINE_BREAKS, "\n").replace('\t', ' ').filter { it == '\n' || !it.isISOControl() }.trim()

internal fun String.toSingleLine(): String = trim().replace(SPACES, " ")
