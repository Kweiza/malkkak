package app.malgyeol.core.ui

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalResources
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** 「1시간 2분」, 「3분 12초」처럼 읽는 길이. 한 시간이 넘으면 초는 뺀다. */
fun Resources.durationText(millis: Long): String {
    val totalSeconds = (millis.coerceAtLeast(0) / 1000).toInt()
    val hours = totalSeconds / 3600
    val minutes = totalSeconds / 60 % 60
    val seconds = totalSeconds % 60
    return when {
        hours > 0 && minutes > 0 -> getString(R.string.ui_hours_minutes, hours, minutes)
        hours > 0 -> getString(R.string.ui_hours, hours)
        minutes > 0 && seconds > 0 -> getString(R.string.ui_minutes_seconds, minutes, seconds)
        minutes > 0 -> getString(R.string.ui_minutes, minutes)
        else -> getString(R.string.ui_seconds, seconds)
    }
}

@Composable
@ReadOnlyComposable
fun durationText(millis: Long): String = LocalResources.current.durationText(millis)

/** 「4.34 GB」. 저장소 화면과 같은 십진 단위를 쓴다. */
fun Resources.sizeText(bytes: Long): String {
    val (unit, divisor, digits) = when {
        bytes >= 1_000_000_000 -> Triple("GB", 1e9, 2)
        bytes >= 1_000_000 -> Triple("MB", 1e6, 0)
        else -> Triple("KB", 1e3, 0)
    }
    val number = NumberFormat.getInstance(textLocale).apply { maximumFractionDigits = digits; minimumFractionDigits = digits }
    return "${number.format(bytes / divisor)} $unit"
}

fun Long.toLocalDateTime(zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime = Instant.ofEpochMilli(this).atZone(zone)

/** 한국어면 「오전 7:41」. */
fun ZonedDateTime.timeText(locale: Locale): String =
    format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))

fun ZonedDateTime.dateText(locale: Locale): String =
    format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))

/** 기기 언어가 아니라 화면 글의 언어다. 둘이 다를 때 한 줄에 두 언어가 섞이지 않게 한다. */
val Resources.textLocale: Locale get() = Locale.forLanguageTag(getString(R.string.ui_locale))

@Composable
@ReadOnlyComposable
fun currentLocale(): Locale = LocalResources.current.textLocale
