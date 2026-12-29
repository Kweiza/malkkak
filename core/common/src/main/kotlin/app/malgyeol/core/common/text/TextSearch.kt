package app.malgyeol.core.common.text

/** 글 안의 자리. 끝 자리는 넣지 않는다. */
data class TextPlace(val start: Int, val end: Int)

/**
 * [query] 가 나오는 곳을 앞에서부터 겹치지 않게 모두 찾는다.
 *
 * 띄어쓰기와 대소문자는 가리지 않는다. 받아 적은 글의 띄어쓰기는 찾는 사람이 쓰는 것과 자주 다르다.
 */
fun findText(text: String, query: String): List<TextPlace> {
    val wanted = query.filterNot(Char::isWhitespace).lowercase()
    if (wanted.isEmpty()) return emptyList()
    val places = IntArray(text.length)
    val letters = StringBuilder(text.length)
    text.forEachIndexed { i, char ->
        if (!char.isWhitespace()) {
            places[letters.length] = i
            letters.append(char.lowercaseChar())
        }
    }
    val found = mutableListOf<TextPlace>()
    var at = letters.indexOf(wanted)
    while (at >= 0) {
        found += TextPlace(places[at], places[at + wanted.length - 1] + 1)
        at = letters.indexOf(wanted, at + wanted.length)
    }
    return found
}
