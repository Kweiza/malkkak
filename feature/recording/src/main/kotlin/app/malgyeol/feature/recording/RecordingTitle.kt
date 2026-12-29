package app.malgyeol.feature.recording

import android.content.Context
import android.text.format.DateFormat
import app.malgyeol.core.ui.textLocale
import app.malgyeol.core.ui.toLocalDateTime
import java.time.format.DateTimeFormatter

/** 「12월 29일 오전 7:41 녹음」. 날짜 순서는 화면 글의 언어를 따른다. */
internal fun Context.defaultRecordingTitle(startedAt: Long): String {
    val locale = resources.textLocale
    val pattern = DateFormat.getBestDateTimePattern(locale, "MMMd hmm a")
    val moment = startedAt.toLocalDateTime().format(DateTimeFormatter.ofPattern(pattern, locale))
    return getString(R.string.recording_default_title, moment)
}
