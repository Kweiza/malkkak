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
import app.malgyeol.core.inference.ComputeDevice
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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
        val schema = File("schemas/${MalgyeolDatabase::class.java.name}/$version.json").readText()
        for (it in schemaStatements(schema)) connection.execSQL(it)
        fill(connection)
    }

    private suspend fun SQLiteConnection.rows(query: String): List<List<String?>> {
        val statement = prepare(query)
        val rows = mutableListOf<List<String?>>()
        while (statement.step()) rows += List(statement.getColumnCount()) { if (statement.isNull(it)) null else statement.getText(it) }
        statement.close()
        return rows
    }

    /** 표마다 열과 행. 그 뒤에 표에 붙은 열은 보지 않고 견줄 수 있다. */
    private class Tables(val columns: Map<String, String>, val rows: Map<String, List<List<String?>>>)

    private suspend fun SQLiteConnection.tables(names: List<String>): Tables {
        val columns = names.associateWith { table ->
            rows("PRAGMA table_info(`$table`)").map { it[1] }.filterNot { "$table.$it" in REMOVED }.joinToString { "`$it`" }
        }
        return Tables(columns, select(columns))
    }

    private suspend fun SQLiteConnection.everyTable(): List<String> = rows("SELECT name FROM sqlite_master WHERE type = 'table'")
        .map { it[0]!! }.filterNot { it.startsWith("sqlite_") || it.startsWith("room_") || it == "android_metadata" }

    private suspend fun SQLiteConnection.select(columns: Map<String, String>): Map<String, List<List<String?>>> =
        columns.mapValues { (table, names) -> rows("SELECT $names FROM `$table`") }

    /** 옛 앱이 적은 것이 [REMOVED] 말고는 하나도 바뀌지 않았고 가리키는 곳이 없는 행도 없다. */
    private suspend fun assertKept(file: File, before: Tables) = sql(file) { connection ->
        assertThat(connection.select(before.columns)).isEqualTo(before.rows)
        assertThat(connection.rows("PRAGMA foreign_key_check")).isEmpty()
    }

    private val version1 = listOf(
        "INSERT INTO folders VALUES (1, '회사', 0)",
        "INSERT INTO recordings ($RECORDING_1) VALUES ('a', '회의', 5, 60000, 100, 'SAVED', NULL, 0, 1, 1, 48000, 1, '마이크', NULL)",
        "INSERT INTO markers VALUES (1, 'a', 1000, 'MEMO', '메모', 5)",
        "INSERT INTO recording_gaps VALUES (1, 'a', 2000, 300, 'OVERRUN')",
        "INSERT INTO processing_runs (id, recording_id, stage, state, processed_samples, total_samples, idle_starts, created_at, updated_at) VALUES (1, 'a', 'TRANSCRIBE', 'DONE', 9, 9, 0, 5, 5), (2, 'a', 'DIARIZE', 'DONE', 9, 9, 0, 5, 5)",
        "INSERT INTO transcript_pieces ($PIECE_1) VALUES (1, 0, 0, 16000, '하나 둘 셋', 0), (1, 1, 16000, 32000, '시각 모름', 0)",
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
        lateinit var before: Tables
        create(file, version = 1) { connection ->
            for (it in version1) connection.execSQL(it)
            before = connection.tables(kept)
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

        assertKept(file, before)
    }

    /** 버전 1 과 같은 녹음에, 고쳐 쓴 글과 나눈 줄과 사람이 만든 화자를 더했다. */
    private val version2 = version1.take(8) + listOf(
        "INSERT INTO transcript_pieces ($PIECE_1) VALUES (1, 2, 32000, 48000, '', 1)",
        "INSERT INTO speakers VALUES (1, 2, 0, '김 부장', NULL), (2, 2, 3, NULL, NULL), (4, 2, NULL, NULL, NULL)",
        "INSERT INTO word_speakers VALUES (1, 0, 1, 0.9, 0, 0, NULL), (1, 1, 2, 0.4, 1, 1, 1), (1, 2, 1, 0.9, 0, 0, NULL)",
        "INSERT INTO utterances ($UTTERANCE_2) VALUES (1, 1, 0, 2, NULL, 0, 900, 1, NULL, 0, NULL, NULL), (2, 1, NULL, NULL, 1, 1000, 2000, NULL, '적어 넣음', 0, NULL, NULL), (3, 1, NULL, NULL, 2, 2000, 3000, NULL, NULL, 0, NULL, NULL)",
        "INSERT INTO utterances ($UTTERANCE_2) VALUES (4, 1, 0, 1, NULL, 0, 700, 1, NULL, 0, NULL, 1), (5, 1, 2, 2, NULL, 800, 900, 1, '삼', 1, 4, 1)",
        "INSERT INTO edits VALUES (1, 1, 'TEXT', 6, NULL), (2, 1, 'SPLIT', 7, NULL)",
        "INSERT INTO utterance_edits VALUES (1, 1, 2, NULL, 0, NULL, '적어 넣음', 0, NULL), (2, 2, 1, NULL, 0, NULL, NULL, 0, NULL)",
        "INSERT INTO dictionary_terms VALUES (1, 'Figma', NULL)",
        "INSERT INTO dictionary_aliases VALUES (1, '피그마')",
    )

    @Test
    fun `버전 2 의 발화마다 원문이 채워지고 나머지는 그대로다`() = runTest {
        val file = File(folder.root, "old.db")
        lateinit var before: Tables
        create(file, version = 2) { connection ->
            for (it in version2) connection.execSQL(it)
            before = connection.tables(connection.everyTable())
        }

        val database = open(file)
        val transcripts = TranscriptRepository(database)
        val shown = transcripts.observe("a").first()
        assertThat(shown.lines.map { it.text }).containsExactly("하나 둘", "삼", "적어 넣음", "").inOrder()
        assertThat(shown.lines.map { it.originalText }).containsExactly("하나 둘", "셋", "시각 모름", "").inOrder()
        assertThat(shown.lines.map { it.speaker.person?.number }).containsExactly(1, 3, null, null).inOrder()
        assertThat(transcripts.observe("a", TranscriptVersion.ORIGINAL).first().lines.map { it.text })
            .containsExactly("하나 둘 셋", "시각 모름", "").inOrder()
        assertThat(transcripts.observeFound("나둘").first().getValue("a").lines.single().id).isEqualTo(4)
        assertThat(transcripts.observeFound("시각").first()).isEmpty()
        assertThat(transcripts.observeSpeakerCounts().first()).containsExactly("a", 3)
        database.close()

        assertKept(file, before)
    }

    /** 버전 3 은 버전 2 에 발화의 원문이 붙은 것이다. */
    private val version3 = version2 + listOf(
        "UPDATE utterances SET original_text = CASE id WHEN 1 THEN '하나 둘 셋' WHEN 2 THEN '시각 모름' WHEN 4 THEN '하나 둘' WHEN 5 THEN '셋' ELSE '' END",
        "INSERT INTO dictionary_terms VALUES (2, '$DECOMPOSED', 1), (3, '하나뿐', NULL)",
        "INSERT INTO dictionary_aliases VALUES (2, '말껼'), (2, '$DECOMPOSED 앱'), (2, '말결 앱')",
    )

    @Test
    fun `버전 3 의 용어 사전이 자주 쓰는 단어로 모두 남는다`() = runTest {
        val file = File(folder.root, "old.db")
        val kept = listOf("transcript_pieces", "words", "speakers", "word_speakers", "utterances", "edits", "utterance_edits")
        lateinit var before: Tables
        create(file, version = 3) { connection ->
            for (it in version3) connection.execSQL(it)
            before = connection.tables(kept)
        }

        val database = open(file)
        val recordings = RecordingRepository(database, ProcessSession("시험"), RecordingFiles(folder.root), Dispatchers.IO)
        val dictionary = DictionaryRepository(database, recordings) { it.length > 1 }
        assertThat(dictionary.observe().first().map { Triple(it.text, it.heard.toSet(), it.folderId) }).containsExactly(
            Triple("Figma", setOf("피그마"), null), Triple("말결", setOf("말껼", "말결 앱"), 1L), Triple("하나뿐", emptySet<String>(), null),
        )
        // 다음 전사부터 쓰인다. 하던 전사는 단어 없이 만들던 것이라 적어 둔 단어장이 없다.
        assertThat(dictionary.listedFor("a").map { it.text }).containsExactly("말결", "Figma", "하나뿐")
        val processing = ProcessingRepository(database)
        assertThat(processing.observeRun(1).first()!!.usesWords).isTrue()
        assertThat(processing.savedWords(1)).isEmpty()
        assertThat(TranscriptRepository(database).observe("a").first().lines.flatMap { it.changes }).isEmpty()
        database.close()

        assertKept(file, before)
    }

    /** 버전 4 는 버전 3 에 시작할 때의 단어장과 바꿔 적은 자리가 붙은 것이다. */
    private val version4 = version3 + listOf(
        "INSERT INTO recordings ($RECORDING_1) VALUES ('b', '전사 전', 6, 1000, 50, 'SAVED', NULL, 1, 0, NULL, 16000, 1, NULL, 'import=m4a'), " +
            "('c', '녹음하다 죽음', 7, 0, 0, 'RECORDING', '죽은 실행', 0, 0, 1, 48000, 1, NULL, NULL)",
        "INSERT INTO run_words VALUES (1, '셋')",
        "INSERT INTO word_changes VALUES (1, 0, 0, 5, 6, 2, 2, '셋', '세', 1.5)",
    )

    @Test
    fun `버전 4 의 모든 표가 그대로이고 휴지통은 비어 있다`() = runTest {
        val file = File(folder.root, "old.db")
        lateinit var before: Tables
        create(file, version = 4) { connection ->
            for (it in version4) connection.execSQL(it)
            before = connection.tables(connection.everyTable())
        }
        assertThat(before.rows.filterValues { it.isEmpty() }.keys).containsExactly("engine_states", "speaker_edits")

        val database = open(file)
        val files = RecordingFiles(folder.root)
        val recordings = RecordingRepository(database, ProcessSession("시험"), files, Dispatchers.IO)
        val trash = Trash(database, recordings, files, { ClockReading(boot = 9, elapsedMillis = 1L shl 40, networkMillis = 1L shl 41) }, {}, Dispatchers.IO)
        // 올라오자마자 날짜가 지난 것을 찾아도 지울 것이 없다.
        trash.deleteExpired()
        assertThat(recordings.observe(RecordingQuery()).first().map { it.id }).containsExactly("c", "b", "a").inOrder()
        assertThat(recordings.observeUnfinished().first().map { it.id }).containsExactly("c")
        assertThat(trash.observe().first()).isEmpty()
        assertThat(TranscriptRepository(database).observe("a").first().lines).hasSize(4)
        database.close()

        assertKept(file, before)
    }

    /** 버전 5 는 버전 4 에 휴지통이 붙은 것이다. */
    private val version5 = version4 + listOf(
        "UPDATE recordings SET trashed_at = 9 WHERE id = 'b'",
        "INSERT INTO trash_clock VALUES (1, 5, 1, 100, NULL)",
        "UPDATE processing_runs SET requested_device = 'CPU', used_device = 'CPU', accelerator_share = 0.0 WHERE id = 1",
    )

    @Test
    fun `버전 5 의 모든 표가 그대로이고 앞서 만든 구간의 장치는 모르는 채로 둔다`() = runTest {
        val file = File(folder.root, "old.db")
        lateinit var before: Tables
        create(file, version = 5) { connection ->
            for (it in version5) connection.execSQL(it)
            before = connection.tables(connection.everyTable())
        }
        assertThat(before.rows.filterValues { it.isEmpty() }.keys).containsExactly("engine_states", "speaker_edits")

        val database = open(file)
        assertThat(TranscriptRepository(database).observe("a").first().lines).hasSize(4)
        assertThat(database.transcripts().pieces("a").map { it.device to it.acceleratorShare }.distinct()).containsExactly(null to null)
        assertThat(ProcessingRepository(database).observeRun(1).first()!!.usedDevice).isEqualTo(ComputeDevice.CPU)
        database.close()

        assertKept(file, before)
    }

    /** 버전 6 은 버전 5 에 구간마다의 장치가 붙은 것이다. */
    private val version6 = version5 + listOf(
        "UPDATE transcript_pieces SET device = 'CPU', accelerator_share = 0.0 WHERE run_id = 1 AND ordinal > 0",
    )

    @Test
    fun `버전 6 의 모든 표가 그대로이고 NPU 로 한 적은 없는 것으로 시작한다`() = runTest {
        val file = File(folder.root, "old.db")
        lateinit var before: Tables
        create(file, version = 6) { connection ->
            for (it in version6) connection.execSQL(it)
            before = connection.tables(connection.everyTable())
        }
        assertThat(before.rows.filterValues { it.isEmpty() }.keys).containsExactly("engine_states", "speaker_edits")

        val database = open(file)
        assertThat(TranscriptRepository(database).observe("a").first().lines).hasSize(4)
        val run = ProcessingRepository(database).observeRun(1).first()!!
        assertThat(run.npuModel to run.npuFailures).isEqualTo(null to 0)
        assertThat(run.usedDevice).isEqualTo(ComputeDevice.CPU)
        assertThat(database.transcripts().pieces("a").map { it.device }).containsExactly(null, ComputeDevice.CPU, ComputeDevice.CPU).inOrder()
        database.close()

        assertKept(file, before)
    }

    /** 버전 7 은 버전 6 에서 고른 장치를 지우고 NPU 로 전사한 기록을 붙인 것이다. */
    private val version7 = version6.filterNot { "requested_device" in it } + listOf(
        "UPDATE processing_runs SET style = 'VERBATIM', npu_model_id = 'npu', npu_model_revision = 'r1', npu_model_sha256 = 'ccc', npu_failures = 1 " +
            "WHERE id = 1",
    )

    @Test
    fun `버전 7 의 모든 표가 그대로이고 앞서 하던 전사는 다시 듣지 않으며 되찾은 단어도 없다`() = runTest {
        val file = File(folder.root, "old.db")
        lateinit var before: Tables
        create(file, version = 7) { connection ->
            for (it in version7) connection.execSQL(it)
            before = connection.tables(connection.everyTable())
        }
        assertThat(before.rows.filterValues { it.isEmpty() }.keys).containsExactly("engine_states", "speaker_edits")

        val database = open(file)
        assertThat(TranscriptRepository(database).observe("a").first().lines.flatMap { it.words }.map { it.isRecovered }.distinct()).containsExactly(false)
        assertThat(ProcessingRepository(database).options("a")!!.rehearsMissed).isFalse()
        database.close()

        assertKept(file, before)
    }

    @Test
    fun `올라온 DB 와 새로 만든 DB 의 표가 같다`() = runTest {
        val olds = listOf(1, 2, 3, 4, 5, 6, 7).map { version -> File(folder.root, "$version.db").also { create(it, version) {} } }
        val shapes = (olds + File(folder.root, "new.db")).map { file ->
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
        for (upgraded in shapes.dropLast(1)) assertThat(upgraded).isEqualTo(shapes.last())
    }

    private companion object {
        /** 옮기면서 지운 열. 모두 사용자에게 보인 적이 없는 것이다. */
        val REMOVED = setOf("processing_runs.requested_device")

        /** 풀어쓴(NFD) 「말결」. */
        const val DECOMPOSED = "\u1106\u1161\u11AF\u1100\u1167\u11AF"

        /** 버전 1 의 recordings 가 가진 열. */
        const val RECORDING_1 = "id, title, created_at, duration_ms, size_bytes, state, capture_session, is_recovered, is_favorite, folder_id, " +
            "sample_rate, channels, input_name, capture_profile"

        /** 버전 1 의 transcript_pieces 가 가진 열. */
        const val PIECE_1 = "run_id, ordinal, begin_sample, end_sample, text, is_failed"

        /** 버전 2 의 utterances 가 가진 열. */
        const val UTTERANCE_2 = "id, run_id, first_word, last_word, piece, start_ms, end_ms, speaker_id, " +
            "edited_text, edited_speaker_set, edited_speaker_id, split_from"
    }
}
