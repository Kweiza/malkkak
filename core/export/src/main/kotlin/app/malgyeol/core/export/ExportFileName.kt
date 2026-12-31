package app.malgyeol.core.export

private val FORBIDDEN = Regex("""[\\/:*?"<>|\p{Cntrl}]""")

/** 안드로이드의 파일 이름 한도는 255바이트다. 같은 이름이 있을 때 시스템이 붙이는 「 (1)」 자리를 남긴다. */
private const val MAX_NAME_BYTES = 200

/** 녹음 제목으로 파일 이름을 만든다. 맥, 윈도, 안드로이드 어디서나 쓸 수 있는 이름이다. */
fun exportFileName(title: String, extension: String, fallback: String): String {
    val cleaned = title.replace(FORBIDDEN, " ").toSingleLine().trimStart('.', ' ').trimEnd('.', ' ')
    var bytes = 0
    val kept = StringBuilder()
    // 이모지처럼 두 글자로 적히는 문자를 반으로 자르지 않는다.
    for (codePoint in cleaned.codePoints()) {
        val character = String(Character.toChars(codePoint))
        bytes += character.toByteArray().size
        if (bytes > MAX_NAME_BYTES) break
        kept.append(character)
    }
    return "${kept.trim().ifEmpty { fallback }}.$extension"
}
