package app.malgyeol.core.database

import androidx.room3.Room
import androidx.sqlite.SQLiteException
import app.cash.turbine.test
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.entity.CheckpointEntity
import app.malgyeol.core.database.entity.EngineStamp
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.entity.SpeakerActivityEntity
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.entity.WordEntity
import app.malgyeol.core.database.model.EditSource
import app.malgyeol.core.database.model.Gap
import app.malgyeol.core.database.model.GapKind
import app.malgyeol.core.database.model.MarkerKind
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.RecordingQuery
import app.malgyeol.core.database.model.RecordingSort
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.RunState
import app.malgyeol.core.database.model.WordTimeSource
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DatabaseTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MalgyeolDatabase
    private lateinit var repository: RecordingRepository

    private fun open(): MalgyeolDatabase = Room
        .databaseBuilder<MalgyeolDatabase>(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
        .configured(Dispatchers.IO)
        .build()

    @Before
    fun setUp() {
        database = open()
        repository = repository(database, "이번 실행")
    }

    private val files by lazy { RecordingFiles(folder.root) }

    private fun repository(database: MalgyeolDatabase, session: String) =
        RecordingRepository(database, ProcessSession(session), files, Dispatchers.IO)

    @After
    fun tearDown() = database.close()

    private fun recording(id: String, title: String = id, createdAt: Long = 0, folderId: Long? = null) =
        NewRecording(id, title, createdAt, folderId, sampleRateHz = 48_000, channels = 1)

    private suspend fun titles(query: RecordingQuery) = repository.observe(query).first().map { it.title }

    // ---- 목록 ----

    @Test
    fun `제목으로 찾을 때 퍼센트와 밑줄을 글자로 본다`() = runTest {
        repository.begin(recording("a", "매출 100% 달성"))
        repository.begin(recording("b", "매출 100 회의"))
        repository.begin(recording("c", "a_b"))
        repository.begin(recording("d", "axb"))

        assertThat(titles(RecordingQuery("100%"))).containsExactly("매출 100% 달성")
        assertThat(titles(RecordingQuery("a_b"))).containsExactly("a_b")
        assertThat(titles(RecordingQuery(" 매출 "))).hasSize(2)
        assertThat(titles(RecordingQuery("A_B"))).containsExactly("a_b")
    }

    @Test
    fun `날짜로 줄 세우고 폴더와 즐겨찾기로 거른다`() = runTest {
        val work = repository.createFolder("회사", now = 0)
        repository.begin(recording("a", createdAt = 1, folderId = work))
        repository.begin(recording("b", createdAt = 3))
        repository.begin(recording("c", createdAt = 2, folderId = work))
        repository.setFavorite("b", true)

        assertThat(titles(RecordingQuery())).containsExactly("b", "c", "a").inOrder()
        assertThat(titles(RecordingQuery(sort = RecordingSort.OLDEST))).containsExactly("a", "c", "b").inOrder()
        assertThat(titles(RecordingQuery(folderId = work))).containsExactly("c", "a").inOrder()
        assertThat(titles(RecordingQuery(favoritesOnly = true))).containsExactly("b")
    }

    @Test
    fun `목록은 바뀔 때마다 새로 나온다`() = runTest {
        repository.observe(RecordingQuery()).test {
            assertThat(awaitItem()).isEmpty()
            repository.begin(recording("a"))
            assertThat(awaitItem().single().state).isEqualTo(RecordingState.RECORDING)
            repository.finish("a", durationMillis = 1_500, sizeBytes = 144_080)
            val saved = awaitItem().single()
            assertThat(saved.state).isEqualTo(RecordingState.SAVED)
            assertThat(saved.durationMillis).isEqualTo(1_500)
            assertThat(saved.isRecovered).isFalse()
        }
    }

    @Test
    fun `폴더를 지워도 녹음은 남는다`() = runTest {
        val work = repository.createFolder("회사", now = 0)
        repository.begin(recording("a", folderId = work))
        assertThat(repository.observeFolders().first().single().recordingCount).isEqualTo(1)

        repository.deleteFolder(work)

        assertThat(repository.observeFolders().first()).isEmpty()
        assertThat(repository.observe(RecordingQuery()).first().single().folderId).isNull()
    }

    @Test
    fun `같은 이름의 폴더는 하나만 생긴다`() = runTest {
        val work = repository.createFolder("회사", now = 0)
        val home = repository.createFolder("집", now = 0)
        assertThat(repository.createFolder(" 회사 ", now = 1)).isEqualTo(work)
        assertThat(repository.renameFolder(home, "회사")).isFalse()
        assertThat(repository.renameFolder(work, "회사")).isTrue()
    }

    // ---- 복구 ----

    @Test
    fun `다른 프로세스가 남긴 녹음만 복구 대상이다`() = runTest {
        repository(database, "죽은 실행").begin(recording("남은 것"))
        repository.begin(recording("지금 녹음 중"))
        assertThat(repository.unfinished().map { it.id }).containsExactly("남은 것")

        repository.finish("남은 것", 1_000, 96_080, isRecovered = true)
        assertThat(repository.unfinished()).isEmpty()
        assertThat(repository.observe(RecordingQuery("남은")).first().single().isRecovered).isTrue()
    }

    @Test
    fun `앱이 닫히지 않고 죽어도 북마크와 빈 구간이 남는다`() = runTest {
        repository.begin(recording("a"))
        repository.addMarker("a", 2_000, MarkerKind.MEMO, "예산 다시 보기", now = 1)
        repository.addMarker("a", 1_000, MarkerKind.BOOKMARK, null, now = 2)
        repository.addGap("a", Gap(1_500, 3_000, GapKind.SILENCED_BY_SYSTEM))

        // 첫 연결을 닫지 않은 채 새 연결로 연다. 강제 종료 뒤 다시 여는 것과 같다.
        val reopened = open()
        try {
            val detail = repository(reopened, "다음 실행").observeDetail("a").first()!!
            assertThat(detail.markers.map { it.positionMillis to it.text })
                .containsExactly(1_000L to null, 2_000L to "예산 다시 보기").inOrder()
            assertThat(detail.gaps.single().lostMillis).isEqualTo(3_000)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `이미 지운 녹음에 늦게 닿은 북마크는 버린다`() = runTest {
        repository.addMarker("없음", 0, MarkerKind.BOOKMARK, null, now = 0)
        repository.addGap("없음", Gap(0, 1, GapKind.USER_PAUSE))
        assertThat(repository.observeDetail("없음").first()).isNull()
    }

    @Test
    fun `지우다가 앱이 죽어도 다음 실행에서 마저 지운다`() = runTest {
        repository.begin(recording("a"))
        files.audio("a").apply { parentFile!!.mkdirs() }.writeText("소리")
        files.markDeleted("a") // 여기서 죽었다고 본다.
        assertThat(files.storedIds()).isEmpty()

        repository.purgeDeleted()

        assertThat(repository.knownIds()).isEmpty()
        assertThat(files.deletedIds()).isEmpty()
    }

    // ---- 전사 결과 ----

    private val engine = EngineStamp("시험 모델", "rev", "fp16", "시험 실행기", "cpu")

    private suspend fun run(recordingId: String, stage: RunStage) = database.transcripts().insertRun(
        ProcessingRunEntity(
            recordingId = recordingId, stage = stage, state = RunState.RUNNING, engine = engine,
            language = "ko", totalMillis = 60_000, createdAt = 0, updatedAt = 0,
        ),
    )

    private fun word(runId: Long, ordinal: Int, text: String) = WordEntity(
        runId = runId, ordinal = ordinal, startMillis = ordinal * 500L, endMillis = ordinal * 500L + 400,
        text = text, confidence = null, timeSource = WordTimeSource.MODEL,
    )

    private fun checkpoint(runId: Long, chunk: Int, state: ByteArray? = null) =
        CheckpointEntity(runId, nextChunk = chunk, processedMillis = chunk * 30_000L, engineState = state, updatedAt = 5)

    @Test
    fun `조각의 결과와 체크포인트는 함께 남거나 함께 없다`() = runTest {
        repository.begin(recording("a"))
        val dao = database.transcripts()
        val run = run("a", RunStage.TRANSCRIBE)
        dao.commitWords(listOf(word(run, 0, "안녕하세요"), word(run, 1, "여러분")), checkpoint(run, 1))

        // 순번이 겹치는 단어가 섞인 조각은 통째로 물러나야 한다.
        val broken = listOf(word(run, 2, "오늘은"), word(run, 1, "겹침"))
        assertThat(runCatching { dao.commitWords(broken, checkpoint(run, 2)) }.exceptionOrNull())
            .isInstanceOf(SQLiteException::class.java)

        assertThat(dao.words(run).map { it.text }).containsExactly("안녕하세요", "여러분").inOrder()
        assertThat(dao.checkpoint(run)!!.nextChunk).isEqualTo(1)
        assertThat(dao.observeRuns("a").first().single().processedMillis).isEqualTo(30_000)
    }

    @Test
    fun `화자 확률과 엔진 상태가 바이트까지 그대로 돌아온다`() = runTest {
        repository.begin(recording("a"))
        val dao = database.transcripts()
        val run = run("a", RunStage.DIARIZE)
        val probabilities = ByteArray(4 * 8 * 4) { it.toByte() }
        dao.commitSpeakerActivity(
            SpeakerActivityEntity(run, 0, 0, 80_000, frameCount = 4, speakerCount = 8, probabilities),
            checkpoint(run, 1, state = byteArrayOf(1, 2, 3)),
        )

        assertThat(dao.speakerActivity(run).single().probabilities).isEqualTo(probabilities)
        assertThat(dao.checkpoint(run)!!.engineState).isEqualTo(byteArrayOf(1, 2, 3))
    }

    @Test
    fun `고쳐도 원문은 그대로이고 기록을 따라 되돌릴 수 있다`() = runTest {
        repository.begin(recording("a"))
        val dao = database.transcripts()
        val run = run("a", RunStage.TRANSCRIBE)
        dao.commitWords(listOf(word(run, 0, "피그마"), word(run, 1, "플러그인")), checkpoint(run, 1))
        val utterance = dao.insertUtterances(
            listOf(UtteranceEntity(runId = run, firstWord = 0, lastWord = 1, startMillis = 0, endMillis = 900, speakerId = null)),
        ).single()

        dao.editUtterance(utterance, "Figma 플러그인", EditSource.DICTIONARY, now = 1)
        dao.editUtterance(utterance, "Figma 플러그인", EditSource.USER, now = 2) // 같은 글이면 기록하지 않는다.
        dao.editUtterance(utterance, null, EditSource.USER, now = 3)

        assertThat(dao.originalText(utterance)).isEqualTo("피그마 플러그인")
        assertThat(dao.utterance(utterance).editedText).isNull()
        assertThat(dao.edits(utterance).map { Triple(it.previousText, it.newText, it.source) }).containsExactly(
            Triple(null, "Figma 플러그인", EditSource.DICTIONARY),
            Triple("Figma 플러그인", null, EditSource.USER),
        ).inOrder()
    }

    @Test
    fun `녹음을 지우면 딸린 결과도 모두 지워진다`() = runTest {
        repository.begin(recording("a"))
        val dao = database.transcripts()
        val run = run("a", RunStage.TRANSCRIBE)
        dao.commitWords(listOf(word(run, 0, "하나")), checkpoint(run, 1))
        repository.delete("a")
        assertThat(dao.words(run)).isEmpty()
        assertThat(dao.checkpoint(run)).isNull()
    }
}
