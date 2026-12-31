package app.malgyeol.core.database

import android.database.SQLException
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.room3.Room
import androidx.room3.useWriterConnection
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.SettingsFile
import app.malgyeol.core.common.SpareSpace
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.RecordingQuery
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 저장공간이 꽉 차 적지 못할 때 화면이 시킨 고치기가 어떻게 되는가. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditRunnerTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MalgyeolDatabase
    private var free = Long.MAX_VALUE
    private val spare by lazy { SpareSpace(File(folder.root, "spare")) { free } }
    private val edits by lazy { EditRunner(spare, CoroutineScope(SupervisorJob() + Dispatchers.Default)) }

    @Before
    fun setUp() {
        database = Room.databaseBuilder<MalgyeolDatabase>(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
            .configured(Dispatchers.IO)
            .build()
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun `적지 못하면 잡아 둔 자리를 내놓고 한 번 더 적는다`() = runTest {
        spare.take()
        free = 0
        var tries = 0
        val written = edits.run { if (++tries == 1) throw SQLException("꽉 찼다") else "적음" }
        assertThat(written).isEqualTo("적음")
        assertThat(edits.hasFailed.value).isFalse()
    }

    @Test
    fun `그래도 적지 못하면 앱을 멈추지 않고 한 번 알린다`() = runTest {
        var tries = 0
        assertThat(edits.run<Unit> { tries++; throw SQLException("꽉 찼다") }).isNull()
        assertThat(tries).isEqualTo(1) // 내놓을 것이 없으면 다시 해도 같다.
        assertThat(edits.hasFailed.value).isTrue()
        edits.acknowledgeFailure()
        assertThat(edits.hasFailed.value).isFalse()

        edits.launch { throw SQLException("꽉 찼다") }
        assertThat(edits.hasFailed.first { it }).isTrue()
    }

    @Test
    fun `저절로 하는 일은 적지 못해도 알리지 않고, 잡아 둔 자리도 쓰지 않는다`() = runTest {
        spare.take()
        free = 0
        var tries = 0
        assertThat(edits.quietly<Unit> { tries++; throw SQLException("꽉 찼다") }).isNull()
        assertThat(tries).isEqualTo(1)
        assertThat(edits.hasFailed.value).isFalse()
        assertThat(File(folder.root, "spare").length()).isEqualTo(SpareSpace.BYTES)
        assertThat(edits.quietly { "적음" }).isEqualTo("적음")
    }

    @Test
    fun `설정을 적지 못하면 알리고, 값은 적혀 있던 그대로다`() = runTest {
        val place = folder.newFolder("settings")
        val settings = SettingsFile(PreferenceDataStoreFactory.create { place.resolve("s.preferences_pb") }, edits)
        val isOn = booleanPreferencesKey("on")
        assertThat(settings.change { it[isOn] = true }).isTrue()

        place.setWritable(false)
        assertThat(settings.change { it[isOn] = false }).isFalse()
        assertThat(settings.data.first()[isOn]).isTrue()
        assertThat(edits.hasFailed.value).isTrue()

        edits.acknowledgeFailure()
        settings.note { it[isOn] = false }
        assertThat(edits.hasFailed.value).isFalse() // 앱이 스스로 남기는 것은 알리지 않는다.
        assertThat(settings.data.first()[isOn]).isTrue()

        place.setWritable(true)
        assertThat(settings.change { it[isOn] = false }).isTrue()
        assertThat(settings.data.first()[isOn]).isFalse()
    }

    @Test
    fun `저장공간이 없어 적지 못한 것을 다른 까닭과 가른다`() = runTest {
        run("CREATE TABLE filler (body BLOB UNIQUE)")
        run("INSERT INTO filler VALUES (x'00')")
        assertThat(failure("INSERT INTO filler VALUES (x'00')").isDiskFull).isFalse()
        run("PRAGMA max_page_count = 1") // 지금보다 줄지는 않는다. 더 커지지 못할 뿐이다.
        assertThat(failure("INSERT INTO filler VALUES (zeroblob(100000))").isDiskFull).isTrue()
    }

    private suspend fun failure(sql: String): SQLException = try {
        run(sql)
        error("적었다")
    } catch (e: SQLException) {
        e
    }

    @Test
    fun `시킨 화면이 먼저 닫혀도 끝까지 적는다`() = runTest {
        val disk = CompletableDeferred<Unit>()
        val written = CompletableDeferred<String>()
        val screen = launch { edits.run { disk.await(); written.complete("적음") } }
        runCurrent()
        screen.cancelAndJoin()
        disk.complete(Unit)
        assertThat(written.await()).isEqualTo("적음")
    }

    @Test
    fun `되살리지 못했으면 되살렸다고 하지 않는다`() = runTest {
        val files = RecordingFiles(folder.newFolder("recordings"))
        val recordings = RecordingRepository(database, ProcessSession("시험"), files, Dispatchers.IO)
        val trash = Trash(database, recordings, files, { ClockReading(1, 0, null) }, {}, Dispatchers.IO)
        val editor = RecordingEditor(recordings, trash, edits)
        for (id in listOf("a", "b")) {
            recordings.begin(NewRecording(id, id, 0, null, 48_000, 1))
            trash.put(id)
        }
        run("CREATE TRIGGER full BEFORE UPDATE ON recordings BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END")
        assertThat(editor.restore("a")).isFalse()
        assertThat(edits.hasFailed.value).isTrue()
        assertThat(trash.observe().first()).hasSize(2)

        run("DROP TRIGGER full")
        edits.acknowledgeFailure()
        assertThat(editor.restore("a")).isTrue()
        assertThat(recordings.observe(RecordingQuery()).first().map { it.id }).containsExactly("a")
        trash.delete("b")
        assertThat(editor.restore("b")).isFalse() // 그 사이 완전히 지워졌다. 적지 못한 것은 아니다.
        assertThat(edits.hasFailed.value).isFalse()
    }

    private suspend fun run(sql: String) = database.useWriterConnection { connection -> connection.usePrepared(sql) { it.step() } }
}
