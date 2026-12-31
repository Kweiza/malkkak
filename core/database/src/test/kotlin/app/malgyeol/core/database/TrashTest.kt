package app.malgyeol.core.database

import android.app.job.JobScheduler
import androidx.room3.Room
import app.cash.turbine.test
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.model.MarkerKind
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RecordingQuery
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.SpeakerPick
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.inference.SpeechAudio
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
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
class TrashTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MalgyeolDatabase
    private lateinit var trash: Trash
    private val files by lazy { RecordingFiles(folder.newFolder("recordings")) }
    private val recordings by lazy { RecordingRepository(database, ProcessSession("시험"), files, Dispatchers.IO) }
    private val transcripts by lazy { TranscriptRepository(database) }
    private val processing by lazy { ProcessingRepository(database) }

    private var clock = ClockReading(boot = 1, elapsedMillis = 0, networkMillis = null)
    private var alarmAfter: Long? = -1

    @Before
    fun setUp() {
        database = Room.databaseBuilder<MalgyeolDatabase>(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
            .configured(Dispatchers.IO)
            .build()
        trash = Trash(database, recordings, files, { clock }, { alarmAfter = it }, Dispatchers.IO)
    }

    @After
    fun tearDown() = database.close()

    private fun wait(time: Duration) {
        clock = clock.copy(elapsedMillis = clock.elapsedMillis + time.inWholeMilliseconds)
    }

    private suspend fun recording(id: String, folderId: Long? = null, bytes: Int = 100) {
        recordings.begin(NewRecording(id, id, 0, folderId, 48_000, 1))
        write(id, bytes)
        recordings.finish(id, 1_000, bytes.toLong())
    }

    private fun write(id: String, bytes: Int = 100) = files.audio(id).run { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes)) }

    private suspend fun listed() = recordings.observe(RecordingQuery()).first().map { it.id }

    private suspend fun trashed() = trash.observe().first().map { it.recording.id }

    /** 파일과 행이 함께 있거나 함께 없다. */
    private suspend fun stored(): Set<String> {
        assertThat(files.deletedIds()).isEmpty()
        assertThat(files.storedIds().toSet()).isEqualTo(recordings.knownIds())
        return recordings.knownIds()
    }

    // ---- 넣고 되살리기 ----

    @Test
    fun `넣었다 되살리면 글과 화자와 고친 것과 북마크와 폴더와 즐겨찾기가 그대로다`() = runTest {
        val work = recordings.createFolder("회사", now = 0)
        database.saveTranscript("a", listOf(Said(0, "하나 둘"), Said(1, "셋")))
        write("a")
        recordings.finish("a", 3_000, 100)
        recordings.moveToFolder("a", work)
        recordings.setFavorite("a", true)
        recordings.addMarker("a", 1_000, MarkerKind.MEMO, "메모", now = 1)
        recordings.addMarker("a", 2_000, MarkerKind.BOOKMARK, null, now = 2)
        val editor = TranscriptEditor(database)
        val lines = transcripts.observe("a").first().lines
        editor.setText(lines[0].id, "고친 글", now = 10)
        editor.setSpeaker(listOf(lines[1].id), SpeakerPick.New, now = 11)
        editor.renameSpeaker(transcripts.observe("a").first().speakers.first().id, "김 부장", now = 12)

        suspend fun everything() = listOf(
            recordings.observeDetail("a").first(), transcripts.observe("a").first(), transcripts.observeEdits("a").first(),
            processing.observeStatus("a").first(), recordings.observeFolders().first(), transcripts.observeSpeakerCounts().first(),
            transcripts.observeFound("고친").first(), files.audio("a").readBytes().toList(),
        )
        val before = everything()
        trash.put("a")
        assertThat(everything()).isNotEqualTo(before)
        trash.restore("a")
        assertThat(everything()).isEqualTo(before)
    }

    @Test
    fun `그 사이 폴더가 지워졌으면 폴더 없이 돌아온다`() = runTest {
        val work = recordings.createFolder("회사", now = 0)
        recording("a", folderId = work)
        trash.put("a")
        recordings.deleteFolder(work)
        trash.restore("a")
        assertThat(recordings.observe(RecordingQuery()).first().single().folderId).isNull()
    }

    @Test
    fun `휴지통의 녹음은 목록과 개수와 찾기와 화자 수와 자세히 보기에 없다`() = runTest {
        val work = recordings.createFolder("회사", now = 0)
        for (id in listOf("a", "b")) {
            database.saveTranscript(id, listOf(Said(0, "예산")))
            recordings.moveToFolder(id, work)
            recordings.setFavorite(id, true)
        }
        database.saveText("c", listOf(Said(0, "예산"))) // 화자를 나누기 전에는 구간에서 찾는다.
        trash.put("a")
        trash.put("c")
        assertThat(listed()).containsExactly("b")
        assertThat(recordings.observe(RecordingQuery(favoritesOnly = true)).first().map { it.id }).containsExactly("b")
        assertThat(recordings.observeFolders().first().single().recordingCount).isEqualTo(1)
        assertThat(transcripts.observeFound("예산").first().keys).containsExactly("b")
        assertThat(transcripts.observeSpeakerCounts().first().keys).containsExactly("b")
        assertThat(recordings.observeDetail("a").first()).isNull()
        assertThat(trashed()).containsExactly("a", "c")
        assertThat(trash.observeCount().first()).isEqualTo(2)
    }

    @Test
    fun `찾는 중이거나 화자 수를 보이는 중이면 드나들 때마다 바뀐다`() = runTest {
        database.saveTranscript("a", listOf(Said(0, "예산")))
        transcripts.observeFound("예산").test {
            assertThat(awaitItem().keys).containsExactly("a")
            trash.put("a")
            assertThat(awaitItem()).isEmpty()
            trash.restore("a")
            assertThat(awaitItem().keys).containsExactly("a")
        }
        transcripts.observeSpeakerCounts().test {
            assertThat(awaitItem().keys).containsExactly("a")
            trash.put("a")
            assertThat(awaitItem()).isEmpty()
        }
    }

    // ---- 전사 ----

    private suspend fun transcribing(id: String): Long {
        recording(id)
        processing.enqueue(id, TranscriptOptions(), now = 0)
        val run = checkNotNull(processing.next())
        processing.begin(run.id, SpeechAudio(File("없음"), 160_000), now = 1)
        processing.savePieces(run.id, emptyList(), 80_000, CPU, now = 2)
        return run.id
    }

    @Test
    fun `전사하던 것은 넣을 때 멈추고 되살리면 멈춘 자리부터 이을 수 있다`() = runTest {
        val run = transcribing("a")
        trash.put("a")
        assertThat(processing.observeStatus("a").first()).isEqualTo(ProcessingStatus.Cancelled(RunStage.TRANSCRIBE, 0.5f))
        trash.restore("a")
        assertThat(processing.next()).isNull() // 저절로 다시 시작하지는 않는다.
        processing.resume("a", now = 3)
        val again = checkNotNull(processing.next())
        assertThat(again.id).isEqualTo(run)
        assertThat(processing.resumePoint(again).nextSample).isEqualTo(80_000)
    }

    @Test
    fun `휴지통의 녹음은 어느 길로도 전사하지 않는다`() = runTest {
        recording("새것")
        transcribing("하던 것")
        recording("충전을 기다림")
        processing.enqueue("충전을 기다림", TranscriptOptions(), now = 3, holdFor = PauseReason.CHARGER)
        recording("모델을 기다림")
        processing.enqueue("모델을 기다림", TranscriptOptions(), now = 3, holdFor = PauseReason.MODEL)
        for (id in listOf("새것", "하던 것", "충전을 기다림", "모델을 기다림")) trash.put(id)

        assertThat(processing.nextHeld(PauseReason.CHARGER)).isNull()
        assertThat(processing.undecided()).isEmpty()
        processing.enqueue("새것", TranscriptOptions(), now = 4) // 녹음이 막 끝나 저절로 전사하려는 때와 같다.
        for (id in listOf("하던 것", "충전을 기다림", "모델을 기다림")) {
            processing.resume(id, now = 5)
            processing.requeueDiarization(id, now = 5)
        }
        processing.requeueLeftBehind(now = 6)
        processing.requeueTimeLimited(now = 6)
        assertThat(processing.next()).isNull()
        assertThat(processing.observeStatus("새것").first()).isEqualTo(ProcessingStatus.None)
    }

    // ---- 완전히 지우기 ----

    @Test
    fun `하나만 완전히 지우거나 모두 비운다`() = runTest {
        for (id in listOf("a", "b", "c", "남김")) recording(id)
        for (id in listOf("a", "b", "c")) trash.put(id)
        assertThat(trash.observe().first().map { it.sizeBytes }).containsExactly(100L, 100L, 100L)
        trash.delete("b")
        assertThat(trashed()).containsExactly("a", "c")
        assertThat(stored()).containsExactly("a", "c", "남김")
        trash.empty()
        assertThat(trashed()).isEmpty()
        assertThat(stored()).containsExactly("남김")
        assertThat(alarmAfter).isNull()
    }

    @Test
    fun `되살린 녹음에 뒤늦게 닿은 완전히 지우기는 아무것도 지우지 않는다`() = runTest {
        recording("a")
        trash.put("a")
        trash.restore("a")
        trash.delete("a")
        assertThat(listed()).containsExactly("a")
        assertThat(stored()).containsExactly("a")
    }

    @Test
    fun `서른 날이 지난 것만 지우고 다음 것이 지워질 때를 맡긴다`() = runTest {
        for (id in listOf("먼저", "나중", "남김")) recording(id)
        trash.put("먼저")
        assertThat(alarmAfter).isEqualTo(30.days.inWholeMilliseconds)
        wait(10.days)
        trash.put("나중")
        assertThat(alarmAfter).isEqualTo(20.days.inWholeMilliseconds)
        assertThat(trash.observe().first().map { it.recording.id to it.daysLeft }).containsExactly("나중" to 30, "먼저" to 20).inOrder()

        wait(20.days - 1.hours)
        trash.deleteExpired()
        assertThat(trashed()).containsExactly("나중", "먼저")
        assertThat(alarmAfter).isEqualTo(1.hours.inWholeMilliseconds)
        wait(1.hours)
        trash.deleteExpired()
        assertThat(trashed()).containsExactly("나중")
        assertThat(stored()).containsExactly("나중", "남김")
        assertThat(alarmAfter).isEqualTo(10.days.inWholeMilliseconds)
    }

    @Test
    fun `되살렸다가 다시 넣으면 그때부터 다시 서른 날이다`() = runTest {
        recording("a")
        trash.put("a")
        wait(29.days)
        trash.restore("a")
        assertThat(alarmAfter).isNull()
        wait(29.days)
        trash.deleteExpired()
        trash.put("a")
        assertThat(trash.observe().first().single().daysLeft).isEqualTo(30)
    }

    // ---- 지우다가 멈췄을 때 ----

    @Test
    fun `지우기로 적은 뒤 어디서 죽어도 다음에 마저 지우고 그 사이에도 보이지 않는다`() = runTest {
        for (id in listOf("적기만 함", "이름을 바꿈", "파일이 없음", "행이 없음", "남김")) recording(id)
        for (id in listOf("적기만 함", "이름을 바꿈", "파일이 없음")) trash.put(id)
        // 비우다가 녹음마다 다른 데서 죽었다고 본다.
        database.trash().condemn(Long.MAX_VALUE)
        files.markDeleted("이름을 바꿈")
        files.directory("파일이 없음").deleteRecursively()
        files.markDeleted("행이 없음")
        database.recordings().delete("행이 없음")

        trash.restore("적기만 함") // 이미 지우기로 한 것은 되살아나지 않는다.
        assertThat(trashed()).isEmpty()
        assertThat(listed()).containsExactly("남김")

        recordings.finishDeleting()
        assertThat(stored()).containsExactly("남김")
    }

    @Test
    fun `파일을 치우지 못하면 행도 남겨 다음에 다시 한다`() = runTest {
        recording("a")
        trash.put("a")
        // 옮겨 갈 이름을 다른 것이 차지하고 있어 표시할 수 없다.
        val blocker = File(folder.root, "recordings/a.deleted").apply { writeText("") }
        trash.delete("a")
        assertThat(recordings.knownIds()).containsExactly("a")
        assertThat(files.audio("a").exists()).isTrue()
        assertThat(trashed()).isEmpty()

        blocker.delete()
        recordings.finishDeleting()
        assertThat(stored()).isEmpty()
    }

    @Test
    fun `파일을 지우다 남은 것이 있으면 행도 남겨 다음에 마저 지운다`() = runTest {
        recording("a")
        trash.put("a")
        files.directory("a").setWritable(false)
        trash.delete("a")
        assertThat(recordings.knownIds()).containsExactly("a")
        assertThat(files.deletedIds()).containsExactly("a")
        assertThat(trashed()).isEmpty()

        File(folder.root, "recordings/a.deleted").setWritable(true)
        recordings.finishDeleting()
        assertThat(stored()).isEmpty()
        assertThat(files.deletedIds()).isEmpty()
    }

    // ---- 깨우기 ----

    @Test
    fun `맡긴 것은 하나뿐이고 비면 거둔다`() {
        val context = RuntimeEnvironment.getApplication()
        val jobs = context.getSystemService(JobScheduler::class.java)
        val schedule = TrashSchedule(context, jobs)
        schedule.set(5_000)
        schedule.set(9_000)
        assertThat(jobs.allPendingJobs.single().minLatencyMillis).isEqualTo(9_000)
        assertThat(jobs.allPendingJobs.single().isPersisted).isTrue()
        schedule.set(null)
        assertThat(jobs.allPendingJobs).isEmpty()
    }
}
