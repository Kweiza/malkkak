package app.malgyeol.core.processing.measure

import java.text.Normalizer
import kotlinx.serialization.Serializable

/**
 * 정답과 견준 글자(음절) 오류.
 *
 * `bench/asr/metrics.py` 의 「문장부호 · 대소문자 무시, 띄어쓰기 제외」와 같은 규칙이다. 숫자를 읽기로 통일하지는
 * 않는다. 그래서 숫자가 없는 정답에만 쓴다.
 */
@Serializable
data class CharacterErrors(val errors: Int, val referenceLength: Int) {
    val rate: Double get() = errors.toDouble() / referenceLength
}

internal fun characterErrors(reference: String, hypothesis: String): CharacterErrors {
    val expected = normalize(reference)
    val actual = normalize(hypothesis)
    require(expected.isNotEmpty()) { "정답이 비어 있다" }
    // 편집 거리. 줄 하나만 들고 간다.
    val row = IntArray(actual.size + 1) { it }
    for (i in expected.indices) {
        var diagonal = row[0]
        row[0] = i + 1
        for (j in actual.indices) {
            val substituted = diagonal + if (expected[i] == actual[j]) 0 else 1
            diagonal = row[j + 1]
            row[j + 1] = minOf(substituted, row[j] + 1, diagonal + 1)
        }
    }
    return CharacterErrors(row.last(), expected.size)
}

private fun normalize(text: String): IntArray =
    Normalizer.normalize(text, Normalizer.Form.NFC).lowercase().codePoints()
        .filter { !Character.isWhitespace(it) && Character.getType(it).toByte() !in IGNORED }.toArray()

/** 유니코드 갈래 P 와 S. */
private val IGNORED = setOf(
    Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
    Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
    Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL,
)
