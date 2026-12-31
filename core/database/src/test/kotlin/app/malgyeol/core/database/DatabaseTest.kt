package app.malgyeol.core.database

import androidx.room3.Room
import app.cash.turbine.test
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.model.Gap
import app.malgyeol.core.database.model.GapKind
import app.malgyeol.core.database.model.MarkerKind
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.RecordingQuery
import app.malgyeol.core.database.model.RecordingSort
import app.malgyeol.core.database.model.RecordingState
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

    @Test
    fun `소리가 없으면 적은 것이 있을 때만 남기고, 없으면 흔적을 지운다`() = runTest {
        for (id in listOf("소리", "메모", "북마크", "빈 것")) repository.begin(recording(id))
        repository.addMarker("메모", 0, MarkerKind.MEMO, "잊지 말 것", now = 1)
        repository.addMarker("북마크", 0, MarkerKind.BOOKMARK, null, now = 1)
        assertThat(repository.finishOrDiscard("소리", frames = 1, durationMillis = 0, sizeBytes = 46)).isTrue()
        assertThat(repository.finishOrDiscard("메모", frames = 0, durationMillis = 0, sizeBytes = 44)).isTrue()
        assertThat(repository.finishOrDiscard("북마크", frames = 0, durationMillis = 0, sizeBytes = 44)).isTrue()
        assertThat(repository.finishOrDiscard("빈 것", frames = 0, durationMillis = 0, sizeBytes = 44)).isFalse()
        val kept = repository.observe(RecordingQuery()).first()
        assertThat(kept.map { it.id }).containsExactly("소리", "메모", "북마크")
        assertThat(kept.map { it.state }.toSet()).containsExactly(RecordingState.SAVED)
        assertThat(repository.knownIds()).hasSize(3)
    }

    // ---- 복구 ----

    @Test
    fun `다른 프로세스가 남긴 녹음만 복구 대상이다`() = runTest {
        repository(database, "죽은 실행").begin(recording("남은 것"))
        repository.begin(recording("지금 녹음 중"))
        assertThat(repository.observeUnfinished().first().map { it.id }).containsExactly("남은 것")

        repository.finish("남은 것", 1_000, 96_080, isRecovered = true)
        assertThat(repository.observeUnfinished().first()).isEmpty()
        assertThat(repository.observe(RecordingQuery()).first().single { it.id == "남은 것" }.isRecovered).isTrue()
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

        repository.finishDeleting()

        assertThat(repository.knownIds()).isEmpty()
        assertThat(files.deletedIds()).isEmpty()
    }
}
