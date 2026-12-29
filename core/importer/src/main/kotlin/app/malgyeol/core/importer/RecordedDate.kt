package app.malgyeol.core.importer

import java.time.DateTimeException
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val MEDIA_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss.SSS'Z'")

/** 2000년. 시계를 모르는 기기는 1904년이나 1970년을 적는다. */
private const val EARLIEST_MILLIS = 946_684_800_000L

/** 미디어 파일에 적힌 때 `20261229T060405.000Z`. 노래의 발매 연도처럼 다른 꼴이거나 믿을 수 없으면 null. */
internal fun mediaDate(text: String?, now: Long): Long? {
    val millis = try {
        LocalDateTime.parse(text ?: return null, MEDIA_DATE).toInstant(ZoneOffset.UTC).toEpochMilli()
    } catch (_: DateTimeException) {
        return null
    }
    return millis.takeIf { isPlausible(it, now) }
}

internal fun isPlausible(millis: Long, now: Long): Boolean =
    millis in EARLIEST_MILLIS..now + Duration.ofDays(1).toMillis()
