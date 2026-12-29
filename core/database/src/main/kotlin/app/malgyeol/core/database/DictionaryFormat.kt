package app.malgyeol.core.database

import android.util.JsonReader
import android.util.JsonToken
import app.malgyeol.core.database.model.PortableTerm
import java.io.IOException
import java.io.StringReader
import org.json.JSONArray
import org.json.JSONObject

/** 단어장 파일의 꼴. 읽지 못하면 null 을 돌려준다. */
enum class DictionaryFormat(val extension: String, val mimeType: String) {
    /** 한 줄에 발음 하나: 단어, 발음, 폴더. 첫 줄은 제목이고, 읽을 때는 제목이 칸의 차례를 정한다. 제목이 없으면 이 차례로 본다. */
    CSV("csv", "text/csv") {
        override fun write(terms: List<PortableTerm>): String = buildString {
            append(BOM) // 이것이 없으면 Excel 이 한글을 깨뜨려 연다.
            append(csvLine(Column.entries.map { it.title }))
            for (term in terms) {
                for (heard in term.heard.ifEmpty { listOf("") }) append(csvLine(listOf(term.text, heard, term.folder.orEmpty())))
            }
        }

        override fun read(text: String): List<PortableTerm>? {
            val rows = parseCsv(text.removePrefix(BOM))?.map { row -> row.map { it.trim().withoutGuard() } }?.filter { row -> row.any(String::isNotEmpty) }
                ?: return null
            val titled = rows.firstOrNull()?.mapNotNull(Column::of)?.takeIf { it.size == rows[0].size && Column.TERM in it }
            val order = titled ?: Column.entries
            val body = if (titled != null) rows.drop(1) else rows
            fun List<String>.cell(column: Column) = getOrNull(order.indexOf(column)).orEmpty()
            if (body.any { it.size !in 2..Column.entries.size || it.cell(Column.TERM).isEmpty() }) return null
            return body.groupBy({ it.cell(Column.TERM) to it.cell(Column.FOLDER).ifEmpty { null } }, { it.cell(Column.HEARD) })
                .map { (key, heard) -> PortableTerm(key.first, heard.filter(String::isNotEmpty), key.second) }
        }
    },
    JSON("json", "application/json") {
        override fun write(terms: List<PortableTerm>): String = JSONObject().put(
            "terms",
            JSONArray(
                terms.map {
                    JSONObject().put("term", it.text).put("heard", JSONArray(it.heard)).apply { if (it.folder != null) put("folder", it.folder) }
                },
            ),
        ).toString(2)

        override fun read(text: String): List<PortableTerm>? = try {
            JsonReader(StringReader(text.removePrefix(BOM))).use { it.readTerms() }?.takeIf { terms -> terms.none { it.text.isBlank() } }
        } catch (_: IOException) {
            null // JSON 이 아니거나 도중에 끝났다.
        } catch (_: IllegalStateException) {
            null // 글이 있을 자리에 다른 것이 있다.
        }
    }, ;

    abstract fun write(terms: List<PortableTerm>): String
    abstract fun read(text: String): List<PortableTerm>?

    companion object {
        /** 이름이나 형식 표시를 믿지 않고 내용으로 가린다. 다른 앱이 준 파일에는 둘 다 틀릴 때가 많다. */
        fun readAny(text: String): List<PortableTerm>? =
            if (text.removePrefix(BOM).trimStart().startsWith("{")) JSON.read(text) else CSV.read(text)
    }
}

private const val BOM = "\uFEFF"

/** @property oldTitle 이 기능이 「용어 사전」 이던 때에 내보낸 파일의 제목. */
private enum class Column(val title: String, val oldTitle: String) {
    TERM("단어", "바른 말"),
    HEARD("발음", "적힌 말"),
    FOLDER("폴더", "폴더"), ;

    companion object {
        fun of(title: String): Column? = entries.find { title == it.title || title == it.oldTitle }
    }
}

/** 아는 칸만 차례로 읽고 나머지는 건너뛴다. 통째로 풀지 않으므로 끝없이 겹친 파일을 받아도 앱이 죽지 않는다. */
private fun JsonReader.readTerms(): List<PortableTerm>? {
    var terms: List<PortableTerm>? = null
    readObject { if (it == "terms") terms = readList { readTerm() } else skipValue() }
    return terms
}

private fun JsonReader.readTerm(): PortableTerm {
    var text = ""
    var heard = emptyList<String>()
    var folder: String? = null
    readObject {
        when (it) {
            "term" -> text = nextString()
            "heard" -> heard = readList { nextString() }
            "folder" -> if (peek() == JsonToken.NULL) nextNull() else folder = nextString()
            else -> skipValue()
        }
    }
    return PortableTerm(text, heard, folder)
}

private fun JsonReader.readObject(onName: (String) -> Unit) {
    beginObject()
    while (hasNext()) onName(nextName())
    endObject()
}

private fun <T> JsonReader.readList(readItem: () -> T): List<T> = buildList {
    beginArray()
    while (hasNext()) add(readItem())
    endArray()
}

/** 스프레드시트는 이 글자로 시작하는 칸을 수식으로 알고 실행한다. 앞에 「'」 를 붙여 막고, 읽을 때 뗀다. */
private const val FORMULA_STARTS = "=+-@\t\r"

private fun String.looksLikeFormula() = trimStart('\'').firstOrNull()?.let { it in FORMULA_STARTS } == true

private fun String.withoutGuard() = if (startsWith('\'') && looksLikeFormula()) drop(1) else this

private fun csvLine(cells: List<String>) = cells.map { if (it.looksLikeFormula()) "'$it" else it }.joinToString(",", postfix = "\r\n") { cell ->
    if (cell.any { it in ",\"\r\n" }) "\"${cell.replace("\"", "\"\"")}\"" else cell
}

/** RFC 4180. 따옴표가 닫히지 않았으면 null. */
private fun parseCsv(text: String): List<List<String>>? {
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val cell = StringBuilder()
    var isQuoted = false
    var i = 0
    fun endRow() {
        row += cell.toString()
        cell.clear()
        rows += row
        row = mutableListOf()
    }
    while (i < text.length) {
        val char = text[i++]
        when {
            isQuoted && char == '"' && text.getOrNull(i) == '"' -> { cell.append('"'); i++ }
            char == '"' && (isQuoted || cell.isEmpty()) -> isQuoted = !isQuoted
            isQuoted -> cell.append(char)
            char == ',' -> { row += cell.toString(); cell.clear() }
            char == '\r' && text.getOrNull(i) == '\n' -> Unit
            char == '\n' || char == '\r' -> endRow()
            else -> cell.append(char)
        }
    }
    if (isQuoted) return null
    if (cell.isNotEmpty() || row.isNotEmpty()) endRow()
    return rows
}
