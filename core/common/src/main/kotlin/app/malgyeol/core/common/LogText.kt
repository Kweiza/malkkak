package app.malgyeol.core.common

/**
 * 로그에 적을 예외. 종류와 우리 코드에서 난 자리만 적는다.
 *
 * 예외의 메시지에는 다른 앱이 건넨 파일의 주소와 이름, 녹음의 제목이 섞여 있을 수 있어 통째로 넘기지 않는다.
 */
fun Throwable.withoutMessage(): String =
    generateSequence(this) { it.cause }.take(MAX_CAUSES).joinToString(" < ") { error ->
        val place = error.stackTrace.firstOrNull { it.className.startsWith("app.malgyeol") }
        error.javaClass.name + place?.let { " (${it.fileName}:${it.lineNumber})" }.orEmpty()
    }

private const val MAX_CAUSES = 5
