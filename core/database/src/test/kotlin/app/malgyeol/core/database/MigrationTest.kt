package app.malgyeol.core.database

import androidx.room3.Room
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.model.EditChange
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.RecordingQuery
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.database.model.person
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 커밋해 둔 스키마로 옛 앱이 만든 것과 같은 DB 를 만들고, 지금 앱으로 연다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {
    @get:Rule val folder = TemporaryFolder()

    private fun open(file: File) = Room.databaseBuilder<MalgyeolDatabase>(RuntimeEnvironment.getApplication(), file.path)
        .configured(Dispatchers.IO)
        .build()

    private suspend fun <T> sql(file: File, use: suspend (SQLiteConnection) -> T): T {
        val connection = BundledSQLiteDriver().open(file.path)
        return try { use(connection) } finally { connection.close() }
    }

    private suspend fun create(file: File, version: Int, fill: suspend (SQLiteConnection) -> Unit) = sql(file) { connection ->
        val schema = JSONObject(File("schemas/${MalgyeolDatabase::class.java.name}/$version.json").readText()).getJSONObject("database")
        for (table in schema.getJSONArray("entities").objects()) {
            val name = table.getString("tableName")
            val statements = listOf(table) + (table.optJSONArray("indices") ?: JSONArray()).objects()
            for (it in statements) connection.execSQL(it.getString("createSql").replace("\${TABLE_NAME}", name))
        }
        val setup = schema.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) connection.execSQL(setup.getString(i))
        connection.execSQL("PRAGMA user_version = $version")
        fill(connection)
    }

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

    private suspend fun SQLiteConnection.rows(query: String): List<List<String?>> {
        val statement = prepare(query)
        val rows = mutableListOf<List<String?>>()
        while (statement.step()) rows += List(statement.getColumnCount()) { if (statement.isNull(it)) null else statement.getText(it) }
        statement.close()
        return rows
    }

    private val version1 = listOf(
        "INSERT INTO folders VALUES (1, '회사', 0)",
        "INSERT INTO recordings VALUES ('a', '회의', 5, 60000, 100, 'SAVED', NULL, 0, 1, 1, 48000, 1, '마이크', NULL)",
        "INSERT INTO markers VALUES (1, 'a', 1000, 'MEMO', '메모', 5)",
        "INSERT INTO recording_gaps VALUES (1, 'a', 2000, 300, 'OVERRUN')",
        "INSERT INTO processing_runs (id, recording_id, stage, state, processed_samples, total_samples, idle_starts, created_at, updated_at) VALUES (1, 'a', 'TRANSCRIBE', 'DONE', 9, 9, 0, 5, 5), (2, 'a', 'DIARIZE', 'DONE', 9, 9, 0, 5, 5)",
        "INSERT INTO transcript_pieces VALUES (1, 0, 0, 16000, '하나 둘 셋', 0), (1, 1, 16000, 32000, '시각 모름', 0)",
        "INSERT INTO words VALUES (1, 0, 0, 0, 300, '하나', 'ALIGNER'), (1, 1, 0, 400, 700, '둘', 'ALIGNER'), (1, 2, 0, 800, 900, '셋', 'ALIGNER')",
        "INSERT INTO speaker_activity VALUES (2, 0, 10000, 8, x'00')",
        "INSERT INTO speakers VALUES (1, 2, 0, '박준성', NULL), (2, 2, 3, NULL, NULL), (3, 2, 5, NULL, 1)",
        "INSERT INTO word_speakers VALUES (1, 0, 1, 0.9, 0, 0, NULL), (1, 1, 2, 0.4, 1, 1, 1), (1, 2, 3, 0.9, 0, 0, NULL)",
        "INSERT INTO utterances VALUES (1, 1, 0, 0, NULL, 0, 300, 1, NULL), (2, 1, 1, 1, NULL, 400, 700, 2, 'two'), (3, 1, 2, 2, NULL, 800, 900, 3, NULL), (4, 1, NULL, NULL, 1, 1000, 2000, NULL, '적어 넣음')",
        "INSERT INTO utterance_edits VALUES (1, 2, NULL, 'too', 'DICTIONARY', 6), (2, 2, 'too', 'two', 'USER', 7), (3, 4, NULL, '적어 넣음', 'USER', 8)",
    )

    @Test
    fun `버전 1 의 녹음과 전사와 고친 글이 모두 남는다`() = runTest {
        val file = File(folder.root, "old.db")
        val kept = listOf(
            "folders", "recordings", "markers", "recording_gaps", "processing_runs", "transcript_pieces", "words", "speaker_activity",
            "speakers", "word_speakers",
        )
        val before = mutableMapOf<String, List<List<String?>>>()
        create(file, version = 1) { connection ->
            for (it in version1) connection.execSQL(it)
            for (table in kept) before[table] = connection.rows("SELECT * FROM $table")
        }

        val database = open(file)
        val transcripts = TranscriptRepository(database)
        val recordings = RecordingRepository(database, ProcessSession("시험"), RecordingFiles(folder.root), Dispatchers.IO)
        assertThat(recordings.observe(RecordingQuery()).first().single().title).isEqualTo("회의")
        val now = transcripts.observe("a").first()
        assertThat(now.lines.map { it.text }).containsExactly("하나", "two", "셋", "적어 넣음").inOrder()
        assertThat(now.lines.map { it.speaker.person?.number }).containsExactly(1, 2, 1, null).inOrder()
        assertThat(now.lines[1].speaker).isInstanceOf(LineSpeaker.Likely::class.java)
        assertThat(now.speakers.map { it.name }).containsExactly("박준성", null).inOrder()
        assertThat(transcripts.observe("a", TranscriptVersion.ORIGINAL).first().lines.map { it.text })
            .containsExactly("하나", "둘", "셋", "시각 모름").inOrder()

        // 옛 기록도 보이고 되돌려진다.
        val edits = transcripts.observeEdits("a").first()
        assertThat(edits.map { it.id to it.change::class }).containsExactly(
            3L to EditChange.Text::class, 2L to EditChange.Text::class, 1L to EditChange.Terms::class,
        ).inOrder()
        val editor = TranscriptEditor(database)
        editor.undo(2, now = 9)
        editor.undo(1, now = 10)
        assertThat(transcripts.observe("a").first().lines[1].text).isEqualTo("둘")
        database.close()

        sql(file) { connection ->
            for (table in kept) assertThat(connection.rows("SELECT * FROM $table")).isEqualTo(before[table])
            assertThat(connection.rows("PRAGMA foreign_key_check")).isEmpty()
        }
    }

    @Test
    fun `올라온 DB 와 새로 만든 DB 의 표가 같다`() = runTest {
        val old = File(folder.root, "old.db")
        create(old, version = 1) {}
        val shapes = listOf(old, File(folder.root, "new.db")).map { file ->
            open(file).run { transcripts().pieces("a"); close() }
            sql(file) { connection ->
                val tables = connection.rows("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").map { it[0] }
                tables.associateWith { table ->
                    val indices = connection.rows("PRAGMA index_list(`$table`)").map { it[1] to it[2] }.toSet()
                    // 열을 뒤에 붙였으므로 차례(cid)는 보지 않는다.
                    val columns = connection.rows("PRAGMA table_info(`$table`)").map { it.drop(1) }.toSet()
                    val keys = connection.rows("PRAGMA foreign_key_list(`$table`)").map { it.drop(2) }.toSet()
                    val indexed = indices.associate { (name, _) -> name to connection.rows("PRAGMA index_info(`$name`)").map { it[2] } }
                    listOf(columns, keys, indices, indexed)
                }
            }
        }
        assertThat(shapes[0]).isEqualTo(shapes[1])
    }
}
