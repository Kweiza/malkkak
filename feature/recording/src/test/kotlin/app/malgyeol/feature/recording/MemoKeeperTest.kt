package app.malgyeol.feature.recording

import androidx.room3.Room
import androidx.room3.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.audio.recorder.Memo
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.SpareSpace
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.database.MalgyeolDatabase
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.NewRecording
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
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
class MemoKeeperTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MalgyeolDatabase
    private lateinit var recordings: RecordingRepository
    private lateinit var edits: EditRunner
    private lateinit var keeper: MemoKeeper

    @Before
    fun setUp() {
        val name = folder.root.resolve("test.db").path
        database = Room.databaseBuilder<MalgyeolDatabase>(RuntimeEnvironment.getApplication(), name).setDriver(BundledSQLiteDriver()).build()
        recordings = RecordingRepository(database, ProcessSession("시험"), RecordingFiles(folder.newFolder("recordings")), Dispatchers.IO)
        edits = EditRunner(SpareSpace(folder.root.resolve("spare")) { 0 }, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        keeper = MemoKeeper(recordings, edits)
    }

    @After
    fun tearDown() = database.close()

    private suspend fun run(sql: String) = database.useWriterConnection { connection -> connection.usePrepared(sql) { it.step() } }

    private suspend fun fillDisk() = run("CREATE TRIGGER full BEFORE INSERT ON markers BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END")

    private suspend fun freeDisk() = run("DROP TRIGGER full")

    private suspend fun record() = recordings.begin(NewRecording(ID, "회의", 0, null, 48_000, 1))

    private suspend fun memos() = recordings.observeDetail(ID).first()!!.markers.map { it.positionMillis to it.text }

    /** 다른 일이 DB 를 쓰고 있어 메모가 차례를 기다리는 동안 [body] 를 한다. */
    private suspend fun whileBusy(body: suspend () -> Unit) {
        val isBusy = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        val other = CoroutineScope(Dispatchers.Default).launch { database.useWriterConnection { isBusy.complete(Unit); done.await() } }
        isBusy.await()
        body()
        done.complete(Unit)
        other.join()
    }

    @Test
    fun `적지 못한 메모는 쥐고 있다가 다시 저장하면 하나만 남는다`() = runTest {
        record()
        keeper.hold(MEMO)
        fillDisk()
        assertThat(keeper.flush()).isFalse()
        assertThat(edits.hasFailed.value).isTrue()
        assertThat(keeper.held.value).isEqualTo(MEMO)
        assertThat(memos()).isEmpty()

        freeDisk()
        assertThat(keeper.flush()).isTrue()
        assertThat(keeper.held.value).isNull()
        assertThat(keeper.flush()).isTrue() // 녹음이 끝나면서 한 번 더 부른다.
        assertThat(memos()).containsExactly(3_000L to "예산 확인")
    }

    @Test
    fun `적는 사이에 화면이 사라져도 적고 놓는다`() = runTest {
        record()
        keeper.hold(MEMO)
        whileBusy {
            val screen = launch { keeper.flush() }
            runCurrent()
            screen.cancelAndJoin()
            assertThat(keeper.held.value).isEqualTo(MEMO)
        }
        // 진짜 스레드가 적으므로 시험의 가짜 시계로 기다리지 않는다.
        withContext(Dispatchers.Default) { withTimeout(5_000) { keeper.held.first { it == null } } }
        assertThat(memos()).containsExactly(3_000L to "예산 확인")
    }

    @Test
    fun `저장과 녹음의 끝이 겹쳐 두 번 적어도 하나만 남는다`() = runTest {
        record()
        keeper.hold(MEMO)
        val writes = mutableListOf<Job>()
        whileBusy { repeat(2) { writes += launch(Dispatchers.Unconfined) { assertThat(keeper.flush()).isTrue() } } }
        writes.joinAll()
        assertThat(memos()).containsExactly(3_000L to "예산 확인")
    }

    @Test
    fun `겹쳐 적으면 뒤의 것은 제 차례에 쥐고 있는 글을 적는다`() = runTest {
        record()
        val writes = mutableListOf<Job>()
        whileBusy {
            for (text in listOf("예산", "예산 확인")) {
                keeper.hold(MEMO.copy(text = text))
                writes += launch(Dispatchers.Unconfined) { keeper.flush() }
            }
            keeper.hold(MEMO.copy(text = "예산 확인하기"))
        }
        writes.joinAll()
        assertThat(memos()).containsExactly(3_000L to "예산 확인하기")
        assertThat(keeper.held.value).isNull()
    }

    /** 녹음이 끝나며 적은 뒤에도 창은 잠깐 떠 있어 「저장」을 누를 수 있다. */
    @Test
    fun `이미 적은 메모를 다시 저장하면 글만 바뀐다`() = runTest {
        record()
        for (text in listOf("예산 확인", "예산 확인하기")) {
            keeper.hold(MEMO.copy(text = text))
            assertThat(keeper.flush()).isTrue()
        }
        assertThat(memos()).containsExactly(3_000L to "예산 확인하기")
    }

    @Test
    fun `같은 자리에서 따로 쓴 메모는 따로 남는다`() = runTest {
        record()
        for (memo in listOf(MEMO, MEMO.copy(startedAtMillis = 200, text = "일정 확인"))) {
            keeper.hold(memo)
            keeper.flush()
        }
        assertThat(memos()).containsExactly(3_000L to "예산 확인", 3_000L to "일정 확인")
    }

    @Test
    fun `빈 메모와 지워진 녹음의 메모는 남길 데가 없으니 놓는다`() = runTest {
        record()
        keeper.hold(MEMO.copy(text = "  "))
        assertThat(keeper.flush()).isTrue()
        assertThat(memos()).isEmpty()

        recordings.delete(ID)
        keeper.hold(MEMO)
        assertThat(keeper.flush()).isTrue()
        assertThat(keeper.held.value).isNull()
        assertThat(edits.hasFailed.value).isFalse()
    }

    private companion object {
        const val ID = "a"
        val MEMO = Memo(ID, positionMillis = 3_000, startedAtMillis = 100, text = " 예산 확인 ")
    }
}
