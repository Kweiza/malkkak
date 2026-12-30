package app.malgyeol.feature.recording

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.wav.WavReader
import app.malgyeol.core.audio.wav.WavWriter
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.ClockReading
import app.malgyeol.core.database.MalgyeolDatabase
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.Trash
import app.malgyeol.core.database.model.MarkerKind
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingQuery
import app.malgyeol.core.database.model.RecordingState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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

/** 앱이 죽은 뒤 디스크와 DB 에 남을 수 있는 모든 조합에서 되살린다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingRecoveryTest {
    @get:Rule val folder = TemporaryFolder()
    private val format = PcmFormat(48_000)
    private lateinit var database: MalgyeolDatabase
    private lateinit var files: RecordingFiles

    @Before
    fun setUp() {
        files = RecordingFiles(folder.newFolder("recordings"))
        database = Room.databaseBuilder<MalgyeolDatabase>(
            RuntimeEnvironment.getApplication(), folder.root.resolve("test.db").path,
        ).setDriver(BundledSQLiteDriver()).build()
    }

    @After
    fun tearDown() = database.close()

    private fun repository(session: String) =
        RecordingRepository(database, ProcessSession(session), files, Dispatchers.IO)

    private val dead by lazy { repository("죽은 실행") }
    private val alive by lazy { repository("지금 실행") }
    private val recovery by lazy {
        RecordingRecovery(RuntimeEnvironment.getApplication(), alive, files, { calls++ }, Dispatchers.IO)
    }

    /** 되살린 뒤 하던 전사를 이으라고 한 횟수. */
    private var calls = 0

    private suspend fun beginRow(repository: RecordingRepository, id: String) =
        repository.begin(NewRecording(id, "제목 $id", createdAt = 1_000, folderId = null, 48_000, 1))

    /** 끝맺지 않은 파일을 남긴다. */
    private fun leaveAudio(id: String, millis: Long) {
        files.directory(id).mkdirs()
        val bytes = ByteArray((format.millisToFrames(millis) * format.frameBytes).toInt()) { 7 }
        WavWriter.create(files.audio(id), format).append(bytes, bytes.size)
    }

    private suspend fun all(): Map<String, Recording> =
        alive.observe(RecordingQuery()).first().associateBy { it.id }

    @Test
    fun `끝맺지 못한 녹음이 휴지통에 있으면 그대로 두고, 꺼내면 앱을 다시 켜지 않아도 되살린다`() = runTest {
        val trash = Trash(database, alive, files, { ClockReading(1, 0, null) }, {}, Dispatchers.IO)
        beginRow(dead, "a")
        leaveAudio("a", 12_340)
        trash.put("a")

        recovery.run()
        assertThat(all()).isEmpty()
        assertThat(recovery.report.value).isNull()

        // 지켜보기 시작했다는 표시. 이것이 끝맺어졌으면 휴지통의 것은 이미 한 번 지나친 것이다.
        beginRow(dead, "먼저")
        leaveAudio("먼저", 1_000)
        backgroundScope.launch { recovery.watch() }
        assertThat(recovery.report.filterNotNull().first()).isEqualTo(RecoveryReport(1, 1_000))
        recovery.acknowledge()

        trash.restore("a")
        assertThat(recovery.report.filterNotNull().first()).isEqualTo(RecoveryReport(1, 12_340))
        assertThat(all().getValue("a").durationMillis).isEqualTo(12_340)
    }

    @Test
    fun `행과 파일이 모두 있으면 제목을 지키고 길이를 채운다`() = runTest {
        beginRow(dead, "a")
        leaveAudio("a", 12_340)

        recovery.run()

        val recovered = all().getValue("a")
        assertThat(recovered.title).isEqualTo("제목 a")
        assertThat(recovered.durationMillis).isEqualTo(12_340)
        assertThat(recovered.state).isEqualTo(RecordingState.SAVED)
        assertThat(recovered.isRecovered).isTrue()
        assertThat(recovered.sizeBytes).isEqualTo(files.audio("a").length())
        assertThat(WavReader(files.audio("a")).use { it.frames }).isEqualTo(format.millisToFrames(12_340))
        assertThat(recovery.report.value).isEqualTo(RecoveryReport(1, 12_340))
        assertThat(calls).isEqualTo(1)
    }

    @Test
    fun `행을 잃었어도 파일만으로 다시 등록한다`() = runTest {
        leaveAudio("b", 5_000)
        files.audio("b").setLastModified(1_800_000_000_000)

        recovery.run()

        val recovered = all().getValue("b")
        assertThat(recovered.durationMillis).isEqualTo(5_000)
        assertThat(recovered.createdAt).isEqualTo(1_800_000_000_000 - 5_000)
        assertThat(recovered.title).isNotEmpty()
    }

    @Test
    fun `표본도 메모도 없으면 흔적을 지우고 알리지 않는다`() = runTest {
        beginRow(dead, "행만")
        beginRow(dead, "둘 다")
        leaveAudio("둘 다", 0)
        leaveAudio("파일만", 0)

        recovery.run()

        assertThat(all()).isEmpty()
        assertThat(calls).isEqualTo(0)
        assertThat(files.storedIds()).isEmpty()
        assertThat(recovery.report.value).isNull()
    }

    @Test
    fun `소리가 없어도 메모가 있으면 남긴다`() = runTest {
        beginRow(dead, "c")
        dead.addMarker("c", 0, MarkerKind.MEMO, "잊지 말 것", now = 0)
        recovery.run()
        assertThat(all().getValue("c").durationMillis).isEqualTo(0)
    }

    @Test
    fun `지금 녹음 중인 것과 끝난 것은 건드리지 않는다`() = runTest {
        beginRow(alive, "녹음 중")
        leaveAudio("녹음 중", 1_000)
        beginRow(dead, "끝난 것")
        leaveAudio("끝난 것", 2_000)
        dead.finish("끝난 것", 2_000, 1)

        recovery.run()

        assertThat(all().getValue("녹음 중").state).isEqualTo(RecordingState.RECORDING)
        assertThat(all().getValue("끝난 것").isRecovered).isFalse()
        assertThat(recovery.report.value).isNull()
    }

    @Test
    fun `두 번 돌려도 같은 녹음을 다시 알리지 않는다`() = runTest {
        beginRow(dead, "a")
        leaveAudio("a", 1_000)
        recovery.run()
        recovery.acknowledge()
        recovery.run()
        assertThat(recovery.report.value).isNull()
        assertThat(all()).hasSize(1)
    }
}
