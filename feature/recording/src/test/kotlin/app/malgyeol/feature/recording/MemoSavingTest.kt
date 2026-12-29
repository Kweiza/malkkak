package app.malgyeol.feature.recording

import androidx.room3.Room
import androidx.room3.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.audio.capture.CaptureMeter
import app.malgyeol.core.audio.capture.CapturePhase
import app.malgyeol.core.audio.capture.CaptureStatus
import app.malgyeol.core.audio.device.Microphone
import app.malgyeol.core.audio.device.MicrophoneCatalog
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.RecorderState
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.SpareSpace
import app.malgyeol.core.database.ClockReading
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.database.MalgyeolDatabase
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.Trash
import app.malgyeol.core.database.model.NewRecording
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MemoSavingTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var database: MalgyeolDatabase
    private lateinit var recordings: RecordingRepository
    private lateinit var viewModel: RecordingViewModel
    private val recorder = DraftKeeper()

    @Before
    fun setUp() {
        database = Room.databaseBuilder<MalgyeolDatabase>(context, folder.root.resolve("test.db").path).setDriver(BundledSQLiteDriver()).build()
        val files = RecordingFiles(folder.newFolder("recordings"))
        recordings = RecordingRepository(database, ProcessSession("시험"), files, Dispatchers.IO)
        val edits = EditRunner(SpareSpace(folder.root.resolve("spare")) { 0 }, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        val trash = Trash(database, recordings, files, { ClockReading(1, 0, null) }, {}, Dispatchers.IO)
        viewModel = RecordingViewModel(recorder, RecordingRequests(), recordings, edits, MicrophoneCatalog(context), trash)
    }

    @After
    fun tearDown() = database.close()

    private suspend fun run(sql: String) = database.useWriterConnection { connection -> connection.usePrepared(sql) { it.step() } }

    private suspend fun memos() = recordings.observeDetail(ID).first()!!.markers.map { it.positionMillis to it.text }

    @Test
    fun `적지 못한 메모는 쓰던 메모로 남고, 적은 메모는 녹음이 끝날 때 또 적지 않게 비운다`() = runTest {
        recordings.begin(NewRecording(ID, "회의", 0, null, 48_000, 1))
        recorder.draftMemo(" 예산 확인 ", 3_000)
        run("CREATE TRIGGER full BEFORE INSERT ON markers BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END")
        assertThat(viewModel.saveMemo(" 예산 확인 ", 3_000)).isFalse()
        assertThat(recorder.draft.value).isEqualTo(" 예산 확인 " to 3_000L)
        assertThat(memos()).isEmpty()

        run("DROP TRIGGER full")
        assertThat(viewModel.saveMemo(" 예산 확인 ", 3_000)).isTrue()
        assertThat(recorder.draft.value.first).isEmpty()
        assertThat(memos()).containsExactly(3_000L to "예산 확인")
    }

    @Test
    fun `적는 사이에 화면이 사라져도 적고 쓰던 메모를 비운다`() = runTest {
        recordings.begin(NewRecording(ID, "회의", 0, null, 48_000, 1))
        recorder.draftMemo("예산 확인", 3_000)
        // 다른 일이 DB 를 쓰고 있어 메모는 차례를 기다린다.
        val isBusy = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        launch(Dispatchers.Default) { database.useWriterConnection { isBusy.complete(Unit); done.await() } }
        isBusy.await()
        val screen = launch { viewModel.saveMemo("예산 확인", 3_000) }
        runCurrent()
        screen.cancelAndJoin()
        assertThat(recorder.draft.value.first).isNotEmpty()
        done.complete(Unit)
        // 진짜 스레드가 적으므로 시험의 가짜 시계로 기다리지 않는다.
        withContext(Dispatchers.Default) { withTimeout(5_000) { recorder.draft.first { it.first.isEmpty() } } }
        assertThat(memos()).containsExactly(3_000L to "예산 확인")
    }

    @Test
    fun `녹음이 끝났으면 쓰던 메모는 녹음기가 적었으니 또 적지 않는다`() = runTest {
        recordings.begin(NewRecording(ID, "회의", 0, null, 48_000, 1))
        recorder.state.value = RecorderState.Idle()
        assertThat(viewModel.saveMemo("예산 확인", 3_000)).isTrue()
        assertThat(memos()).isEmpty()
    }

    /** 녹음하는 중이고, 쓰던 메모를 쥐고 있기만 하는 녹음기. */
    private class DraftKeeper : Recorder {
        val draft = MutableStateFlow("" to 0L)
        override val state = MutableStateFlow<RecorderState>(RecorderState.Active(ID, "회의", CaptureStatus(CapturePhase.RECORDING), microphone = null))
        override val meter = MutableStateFlow(CaptureMeter.EMPTY)
        override fun draftMemo(text: String, positionMillis: Long) { draft.value = text to positionMillis }
        override fun start(folderId: Long?) = error("부르지 않는다")
        override fun pause() = error("부르지 않는다")
        override fun resume() = error("부르지 않는다")
        override fun stop() = error("부르지 않는다")
        override fun selectMicrophone(microphone: Microphone) = error("부르지 않는다")
        override fun addBookmark() = error("부르지 않는다")
        override fun addMemo(text: String, positionMillis: Long) = error("부르지 않는다")
        override fun acknowledge() = error("부르지 않는다")
    }

    private companion object {
        const val ID = "a"
    }
}
