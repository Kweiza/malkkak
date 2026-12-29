package app.malgyeol.core.database

import org.json.JSONArray
import org.json.JSONObject

/**
 * 커밋해 둔 스키마([schema], `schemas/…/<버전>.json` 의 내용)로 그 버전의 앱이 만든 것과 같은 빈 DB 를 만드는 SQL.
 *
 * 단위 시험과 app/e2e 가 함께 쓴다. 앱에는 들어가지 않는다.
 */
fun schemaStatements(schema: String): List<String> {
    val database = JSONObject(schema).getJSONObject("database")
    return buildList {
        for (table in database.getJSONArray("entities").objects()) {
            for (it in listOf(table) + (table.optJSONArray("indices") ?: JSONArray()).objects()) {
                add(it.getString("createSql").replace("\${TABLE_NAME}", table.getString("tableName")))
            }
        }
        val setup = database.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) add(setup.getString(i))
        add("PRAGMA user_version = ${database.getInt("version")}")
    }
}

private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
