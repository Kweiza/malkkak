package app.malgyeol.core.inference

/**
 * 받아 적을 때 알아듣게 할 단어 하나. 한도는 `native/asr/include/malgyeol_asr.h` 의 것이다.
 *
 * @property text 적을 꼴.
 * @property readings 소리 나는 대로 적은 것. 로마자 단어는 이것이 있어야 잘 알아듣는다.
 */
data class ListedWord(val text: String, val readings: List<String> = emptyList()) {
    companion object {
        const val MAX_WORDS = 1_000
        const val MAX_READINGS = 8

        /** 단어나 발음 하나의 UTF-8 바이트 수. 한글 40자다. */
        const val MAX_BYTES = 120
    }
}

/** 전사 엔진이 이 말을 단어나 발음으로 받는지. 규칙은 엔진에만 있다. */
fun interface ListedWordCheck {
    /** @param text 한글은 완성형(NFC)이어야 한다. */
    fun isUsable(text: String): Boolean
}

/**
 * 한 줄에 단어 하나, 탭 뒤로 발음. 엔진에 넘길 때와 이어서 할 때 쓰려고 적어 둘 때의 꼴이다.
 *
 * 엔진은 제어 문자가 든 말을 받지 않으므로 줄과 탭이 말에 섞이지 않는다.
 */
fun List<ListedWord>.toLines(): String = joinToString("\n") { (listOf(it.text) + it.readings).joinToString("\t") }

/** [toLines] 의 거꾸로. */
fun String.toListedWords(): List<ListedWord> = if (isEmpty()) emptyList() else lines().map { line ->
    val parts = line.split('\t')
    ListedWord(parts.first(), parts.drop(1))
}
