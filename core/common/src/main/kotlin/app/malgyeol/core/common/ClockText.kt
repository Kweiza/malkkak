package app.malgyeol.core.common

/** 1시간 미만은 `12:03`, 그 이상은 `1:02:03`. 녹음 시계와 재생 위치에 함께 쓴다. */
fun clockText(millis: Long): String {
    val totalSeconds = millis.coerceAtLeast(0) / 1000
    val hours = totalSeconds / 3600
    val minutes = totalSeconds / 60 % 60
    val seconds = totalSeconds % 60
    val tail = "${minutes.twoDigits()}:${seconds.twoDigits()}"
    return if (hours > 0) "$hours:$tail" else tail
}

private fun Long.twoDigits() = toString().padStart(2, '0')
