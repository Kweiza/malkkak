package app.malgyeol.core.export

/** `01:02:03,045`. 100시간이 넘으면 시의 자리가 늘어난다. */
internal fun subtitleClock(millis: Long, decimalMark: Char): String {
    val (hours, minutes, seconds) = split(millis)
    return "${hours.pad(2)}:${minutes.pad(2)}:${seconds.pad(2)}$decimalMark${(millis % 1000).pad(3)}"
}

/** 읽는 글의 시각. 한 파일 안에서는 자릿수가 같다. */
internal class ReadingClock(longestMillis: Long) {
    private val withHours = longestMillis >= 3_600_000

    fun text(millis: Long): String {
        val (hours, minutes, seconds) = split(millis)
        val tail = "${minutes.pad(2)}:${seconds.pad(2)}"
        return if (withHours) "${hours.pad(2)}:$tail" else tail
    }

    companion object {
        fun of(document: ExportDocument) =
            ReadingClock(maxOf(document.durationMillis, document.utterances.maxOfOrNull { it.startMillis } ?: 0))
    }
}

private fun split(millis: Long): Triple<Long, Long, Long> {
    val seconds = millis / 1000
    return Triple(seconds / 3600, seconds / 60 % 60, seconds % 60)
}

private fun Long.pad(length: Int) = toString().padStart(length, '0')
