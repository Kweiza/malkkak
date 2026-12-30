package app.malgyeol.core.importer

import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaFormat
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.audio.capture.StorageProbe
import app.malgyeol.core.audio.wav.WavReader
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.ROOM_FOR_RECORDING_BYTES
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.UrgentWork
import app.malgyeol.core.database.MalgyeolDatabase
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.Gap
import app.malgyeol.core.database.model.GapKind
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingQuery
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.importer.decode.AudioDecoder
import app.malgyeol.core.importer.decode.DeclaredLength
import app.malgyeol.core.importer.decode.DecodeEnd
import app.malgyeol.core.importer.decode.DecodedAudio
import app.malgyeol.core.importer.decode.PcmEncoding
import app.malgyeol.core.importer.decode.PcmLayout
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaExtractor
import org.robolectric.shadows.util.DataSource

/** 해독기만 가짜로 바꾸고 파일과 DB 는 진짜로 쓴다. 진짜 해독은 scripts/android/verify_import.py 가 기기에서 본다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImportQueueTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MalgyeolDatabase
    private lateinit var repository: RecordingRepository
    private lateinit var files: RecordingFiles
    private var freeBytes = 10L * 1024 * 1024 * 1024
    private val decoder = FakeDecoder()
    private val isUrgent = MutableStateFlow(false)

    @Before
    fun setUp() {
        files = RecordingFiles(folder.newFolder("recordings"))
        database = Room.databaseBuilder<MalgyeolDatabase>(
            RuntimeEnvironment.getApplication(), folder.root.resolve("test.db").path,
        ).setDriver(BundledSQLiteDriver()).build()
        repository = RecordingRepository(database, ProcessSession("지금"), files, Dispatchers.IO)
    }

    @After
    fun tearDown() = database.close()

    private val staged: File get() = folder.root.resolve("imports")

    private fun queue(session: String = "지금"): ImportQueue {
        val staging = ImportStaging(staged, ProcessSession(session))
        val storage = StorageProbe { freeBytes }
        val sources = object : SourceFiles {
            override fun describe(uri: Uri): SourceInfo {
                val file = File(checkNotNull(uri.path))
                return SourceInfo(file.name, extensionOf(file.name), 1_700_000_000_000)
            }

            override fun open(uri: Uri): ParcelFileDescriptor {
                val file = File(checkNotNull(uri.path))
                if (!file.exists()) throw ImportException(ImportProblem.UNREADABLE)
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
        }
        val importer = RecordingImporter(
            RuntimeEnvironment.getApplication(), sources, decoder, staging, files, repository, storage, UrgentWork(isUrgent), Dispatchers.IO,
        )
        return ImportQueue(importer, sources, staging, storage, Dispatchers.IO)
    }

    /** [tracks] 는 추출기가 그 파일에서 보는 트랙의 형식. 가짜 추출기는 파일을 크기로 알아본다. */
    private fun source(name: String, bytes: Int = 1_000, tracks: List<String> = emptyList()): Uri {
        DataSource.setFileDescriptorTransform { file, _ -> "${FileInputStream(file).channel.size()}" }
        for (mime in tracks) {
            val format = MediaFormat().apply { setString(MediaFormat.KEY_MIME, mime) }
            ShadowMediaExtractor.addTrack(DataSource.toDataSource("$bytes"), format, ByteArray(0))
        }
        return Uri.fromFile(folder.root.resolve(name).apply { writeBytes(ByteArray(bytes) { it.toByte() }) })
    }

    private suspend fun recordings(): List<Recording> = repository.observe(RecordingQuery()).first()

    private suspend fun gaps(): List<Gap> = recordings().flatMap { repository.observeDetail(it.id).first()!!.gaps }

    /** 가져오는 자리에 남은 파일. */
    private fun leftovers(): List<String> = staged.walk().filter(File::isFile).map { it.name }.toList()

    @Test
    fun `가져온 파일은 녹음이 되고 원본이 함께 남는다`() = runBlocking<Unit> {
        val queue = queue()
        queue.add(listOf(source("주간 회의.m4a")), folderId = null)
        queue.drain()

        val item = queue.items.value.single()
        assertThat(item.status).isEqualTo(ImportStatus.Done(durationMillis = 2_000))
        val recording = recordings().single()
        assertThat(recording.id).isEqualTo(item.id)
        assertThat(recording.title).isEqualTo("주간 회의")
        assertThat(recording.state).isEqualTo(RecordingState.SAVED)
        assertThat(recording.isRecovered).isFalse()
        assertThat(recording.durationMillis).isEqualTo(2_000)
        assertThat(recording.createdAt).isEqualTo(1_700_000_000_000)
        assertThat(recording.inputName).isEqualTo("가져온 M4A 파일")
        assertThat(recording.channels).isEqualTo(1)

        val original = checkNotNull(files.storedOriginal(item.id))
        assertThat(original.name).isEqualTo("original.m4a")
        assertThat(original.readBytes()).isEqualTo(ByteArray(1_000) { it.toByte() })
        assertThat(recording.sizeBytes).isEqualTo(files.audio(item.id).length() + 1_000)
        assertThat(files.directory(item.id).list()!!.toList()).containsExactly("audio.wav", "original.m4a")
        assertThat(leftovers()).isEmpty()
    }

    @Test
    fun `표본은 하나도 바뀌지 않고 WAV 에 담긴다`() = runBlocking<Unit> {
        val queue = queue()
        queue.add(listOf(source("a.wav")), null)
        queue.drain()
        WavReader(files.audio(queue.items.value.single().id)).use { wav ->
            assertThat(wav.format.sampleRateHz).isEqualTo(48_000)
            val bytes = ByteArray(wav.frames.toInt() * 2)
            var at = 0
            val part = ByteArray(4_096)
            while (true) {
                val count = wav.read(part)
                if (count < 0) break
                part.copyInto(bytes, at, 0, count)
                at += count
            }
            assertThat(bytes).isEqualTo(decoder.monoBytes())
        }
    }

    @Test
    fun `48kHz 를 넘으면 낮추고 길이는 지킨다`() = runBlocking<Unit> {
        decoder.layout = PcmLayout(96_000, 2, 0xC, PcmEncoding.S16)
        val queue = queue()
        queue.add(listOf(source("a.flac")), null)
        queue.drain()
        val recording = recordings().single()
        assertThat(recording.sampleRateHz).isEqualTo(48_000)
        assertThat(recording.durationMillis).isEqualTo(2_000)
    }

    @Test
    fun `도중에 표본율이 바뀌어도 시간이 늘거나 줄지 않는다`() = runBlocking<Unit> {
        decoder.laterLayout = PcmLayout(24_000, 1, 0, PcmEncoding.S16)
        val queue = queue()
        queue.add(listOf(source("a.ogg")), null)
        queue.drain()
        assertThat(abs(recordings().single().durationMillis - 2_000)).isAtMost(1)
    }

    @Test
    fun `큰 원본은 두지 않는다`() = runBlocking<Unit> {
        val queue = queue()
        queue.add(listOf(source("영상.mp4", bytes = 150_000)), null)
        queue.drain()
        val recording = recordings().single()
        assertThat(files.storedOriginal(recording.id)).isNull()
        assertThat(recording.sizeBytes).isEqualTo(files.audio(recording.id).length())
    }

    @Test
    fun `영상이 들었으면 작아도 원본을 두지 않는다`() = runBlocking<Unit> {
        // 가짜 해독기의 WAV 는 768kbps 다. 그 절반(384kbps) 아래인 영상이 크기만 보는 규칙을 빠져나갔다.
        val seconds = decoder.monoBytes().size / 96_000
        val videos = listOf(
            200 to listOf("video/avc", "audio/mp4a-latm"),
            380 to listOf("audio/mp4a-latm", "video/hevc"),
            300 to listOf("application/octet-stream", "audio/mp4a-latm"), // 추출기가 모르는 영상
        )
        for ((kbps, tracks) in videos) {
            val queue = queue()
            queue.add(listOf(source("회의 $kbps.mp4", bytes = kbps * 125 * seconds, tracks)), null)
            queue.drain()
            val id = queue.items.value.single().id
            assertThat(files.directory(id).list()!!.toList()).containsExactly("audio.wav")
            assertThat(recordings().first { it.id == id }.sizeBytes).isEqualTo(files.audio(id).length())
        }
        assertThat(leftovers()).isEmpty()
    }

    @Test
    fun `소리만 든 MP4 는 원본을 둔다`() = runBlocking<Unit> {
        val queue = queue()
        queue.add(listOf(source("소리만.mp4", tracks = listOf("audio/mp4a-latm", "text/3gpp-tt"))), null)
        queue.drain()
        assertThat(files.storedOriginal(queue.items.value.single().id)?.name).isEqualTo("original.mp4")
    }

    @Test
    fun `하나가 실패해도 나머지는 가져오고 실패한 것은 흔적이 없다`() = runBlocking<Unit> {
        val queue = queue()
        decoder.failure = 77L to ImportProblem.NO_AUDIO
        queue.add(
            listOf(source("소리 없음.mp4", 77), Uri.fromFile(folder.root.resolve("없는 파일.mp3")), source("정상.mp3")), null,
        )
        queue.drain()
        assertThat(queue.items.value.map { it.status }).containsExactly(
            ImportStatus.Failed(ImportProblem.NO_AUDIO),
            ImportStatus.Failed(ImportProblem.UNREADABLE),
            ImportStatus.Done(2_000),
        ).inOrder()
        assertThat(recordings().map { it.title }).containsExactly("정상")
        assertThat(files.storedIds()).hasSize(1)
        assertThat(leftovers()).isEmpty()

        queue.dismissSettled()
        assertThat(queue.items.value).isEmpty()
    }

    @Test
    fun `한 표본도 없으면 가져오지 못한 것이다`() = runBlocking<Unit> {
        decoder.pieces = 0
        val queue = queue()
        queue.add(listOf(source("빈 것.m4a")), null)
        queue.drain()
        assertThat(queue.items.value.single().status).isEqualTo(ImportStatus.Failed(ImportProblem.NO_AUDIO))
        assertThat(recordings()).isEmpty()
    }

    @Test
    fun `도중에 깨진 파일은 앞부분을 남기고 그렇다고 말한다`() = runBlocking<Unit> {
        decoder.end = DecodeEnd.BROKEN
        val queue = queue()
        queue.add(listOf(source("깨짐.mp3")), null)
        queue.drain()
        assertThat(queue.items.value.single().status).isEqualTo(ImportStatus.Done(2_000, Shortfall.Broken))
        assertThat(gaps()).containsExactly(Gap(2_000, 0, GapKind.SOURCE_CUT))
    }

    @Test
    fun `적힌 길이가 열 배 길거나 짧아도 실제 소리만큼 가져온다`() = runBlocking<Unit> {
        val queue = queue()
        decoder.declaredMillis = 200
        queue.add(listOf(source("짧게 적힘.m4a")), null)
        queue.drain()
        decoder.declaredMillis = 20_000
        queue.add(listOf(source("길게 적힘.m4a")), null)
        queue.drain()
        assertThat(queue.items.value.map { it.status })
            .containsExactly(ImportStatus.Done(2_000), ImportStatus.Done(2_000, Shortfall.Shorter(20_000))).inOrder()
        assertThat(gaps()).containsExactly(Gap(2_000, 18_000, GapKind.SOURCE_CUT))
    }

    @Test
    fun `적힌 길이가 0 이어도 진행률은 수다`() = runBlocking<Unit> {
        decoder.declaredMillis = 0
        decoder.pieces = 1
        decoder.layout = PcmLayout(48_000, 1, 0, PcmEncoding.S16)
        decoder.framesPerPiece = 10
        val queue = queue()
        val seen = CopyOnWriteArrayList<ImportStatus>()
        val watcher = launch(Dispatchers.Unconfined) { queue.items.collect { items -> seen += items.map { it.status } } }
        queue.add(listOf(source("아주 짧은 것.wav")), null)
        queue.drain()
        watcher.cancel()
        assertThat(seen.filterIsInstance<ImportStatus.Working>().mapNotNull { it.fraction }.filter(Float::isNaN)).isEmpty()
    }

    @Test
    fun `공간이 모자라면 쓰던 것을 지우고 녹음할 자리를 남긴다`() = runBlocking<Unit> {
        freeBytes = ROOM_FOR_RECORDING_BYTES + 1_000
        val queue = queue()
        queue.add(listOf(source("a.m4a")), null)
        queue.drain()
        assertThat(queue.items.value.single().status).isEqualTo(ImportStatus.Failed(ImportProblem.NO_SPACE))
        assertThat(recordings()).isEmpty()
        assertThat(leftovers()).isEmpty()
    }

    @Test
    fun `하고 있는 것을 그만두면 지우고 다음 것으로 넘어간다`() = runBlocking<Unit> {
        val queue = queue()
        queue.add(listOf(source("그만둘 것.m4a"), source("기다리다 그만둘 것.m4a"), source("남길 것.m4a")), null)
        val (first, second, third) = queue.items.value.map { it.id }
        val reached = CompletableDeferred<Unit>()
        val released = CountDownLatch(1)
        decoder.onPiece = { reached.complete(Unit); released.await() }
        val worker = launch { queue.drain() }
        reached.await()
        queue.cancel(first)
        queue.cancel(second)
        released.countDown()
        worker.join()
        assertThat(queue.items.value.map { it.id }).containsExactly(third)
        assertThat(recordings().map { it.title }).containsExactly("남길 것")
        assertThat(leftovers()).isEmpty()
    }

    @Test
    fun `줄이 통째로 멈추면 남은 것에 까닭을 적는다`() = runBlocking<Unit> {
        val queue = queue()
        queue.add(listOf(source("a.m4a"), source("b.m4a")), null)
        val reached = CompletableDeferred<Unit>()
        val released = CountDownLatch(1)
        decoder.beforePiece = { reached.complete(Unit); released.await() }
        val worker = launch { queue.drain() }
        reached.await()
        worker.cancel()
        queue.abort(ImportProblem.TIME_LIMIT)
        released.countDown()
        worker.join()
        assertThat(queue.items.value.map { it.status }.distinct()).containsExactly(ImportStatus.Failed(ImportProblem.TIME_LIMIT))
        assertThat(recordings()).isEmpty()
    }

    private suspend fun ImportQueue.awaitStatus(id: String, status: ImportStatus) =
        withTimeout(10_000) { items.first { items -> items.single { it.id == id }.status == status } }

    /** 첫 조각을 푼 바로 뒤에 급한 일이 생기게 한다. 줄이 그것을 볼 때까지 기다리지 않으면 다음 조각으로 넘어간다. */
    private fun becomeUrgentAfterFirstPiece() {
        decoder.onPiece = { piece ->
            if (piece == 1) {
                isUrgent.value = true
                Thread.sleep(200)
            }
        }
    }

    @Test
    fun `급한 일이 생기면 그 자리에서 쉬고 지나가면 멈춘 자리부터 잇는다`() = runBlocking<Unit> {
        val queue = queue()
        queue.add(listOf(source("a.m4a")), null)
        val id = queue.items.value.single().id
        becomeUrgentAfterFirstPiece()
        val worker = launch { queue.drain() }
        queue.awaitStatus(id, ImportStatus.Resting)
        val written = File(staged, "지금/$id/audio.wav").length()
        delay(300)
        assertThat(queue.items.value.single().status).isEqualTo(ImportStatus.Resting)
        assertThat(File(staged, "지금/$id/audio.wav").length()).isEqualTo(written)
        assertThat(recordings()).isEmpty()

        isUrgent.value = false
        withTimeout(10_000) { worker.join() }
        assertThat(queue.items.value.single().status).isEqualTo(ImportStatus.Done(2_000))
        assertThat(decoder.starts).isEqualTo(1)
        assertThat(files.audio(id).readBytes().takeLast(decoder.monoBytes().size)).isEqualTo(decoder.monoBytes().toList())
    }

    @Test
    fun `쉬는 동안에도 그만두면 곧바로 지운다`() = runBlocking<Unit> {
        val queue = queue()
        queue.add(listOf(source("그만둘 것.m4a"), source("남길 것.m4a")), null)
        val (first, second) = queue.items.value.map { it.id }
        becomeUrgentAfterFirstPiece()
        val worker = launch { queue.drain() }
        queue.awaitStatus(first, ImportStatus.Resting)
        queue.cancel(first)
        // 다음 것도 시작하지 않고 쉰다.
        queue.awaitStatus(second, ImportStatus.Resting)
        assertThat(queue.items.value.map { it.id }).containsExactly(second)
        assertThat(File(staged, "지금/$first").exists()).isFalse()
        assertThat(decoder.starts).isEqualTo(1)

        decoder.onPiece = {}
        isUrgent.value = false
        withTimeout(10_000) { worker.join() }
        assertThat(recordings().map { it.title }).containsExactly("남길 것")
        assertThat(leftovers()).isEmpty()
    }

    @Test
    fun `쉬는 동안 줄이 통째로 멈추면 까닭을 적고 치운다`() = runBlocking<Unit> {
        val queue = queue()
        queue.add(listOf(source("a.m4a")), null)
        becomeUrgentAfterFirstPiece()
        val worker = launch { queue.drain() }
        queue.awaitStatus(queue.items.value.single().id, ImportStatus.Resting)
        worker.cancel()
        queue.abort(ImportProblem.TIME_LIMIT)
        withTimeout(10_000) { worker.join() }
        assertThat(queue.items.value.single().status).isEqualTo(ImportStatus.Failed(ImportProblem.TIME_LIMIT))
        assertThat(recordings()).isEmpty()
        assertThat(leftovers()).isEmpty()
    }

    @Test
    fun `급한 동안 맡긴 파일은 그사이에 지워져도 가져온다`() = runBlocking<Unit> {
        isUrgent.value = true
        val queue = queue()
        val uri = source("잠깐 있는 것.m4a")
        queue.add(listOf(uri), null)
        val worker = launch { queue.drain() }
        queue.awaitStatus(queue.items.value.single().id, ImportStatus.Resting)
        assertThat(decoder.starts).isEqualTo(0)
        assertThat(File(checkNotNull(uri.path)).delete()).isTrue()
        isUrgent.value = false
        withTimeout(10_000) { worker.join() }
        assertThat(queue.items.value.single().status).isEqualTo(ImportStatus.Done(2_000))
    }

    @Test
    fun `앱이 죽으면 가져오던 것을 지우고 이름을 알린다`() = runBlocking<Unit> {
        val dead = ImportStaging(staged, ProcessSession("죽은 실행"))
        dead.create("1", "나 회의.m4a")
        File(dead.files.directory("1"), "audio.wav").writeBytes(ByteArray(100))
        dead.create("2", "가 회의.m4a")
        val alive = queue()
        alive.add(listOf(source("지금 것.m4a")), null)

        alive.clearLeftovers()

        assertThat(alive.interrupted.value).containsExactly("가 회의.m4a", "나 회의.m4a").inOrder()
        assertThat(staged.list()!!.toList()).containsExactly("지금")
        // 녹음 복구가 볼 자리에는 처음부터 아무것도 없었다.
        assertThat(files.storedIds()).isEmpty()
        alive.drain()
        assertThat(recordings()).hasSize(1)

        alive.acknowledgeInterrupted()
        alive.clearLeftovers()
        assertThat(alive.interrupted.value).isEmpty()
    }

    // ---- 줄을 돌리는 서비스 ----

    private val app = RuntimeEnvironment.getApplication()
    private val shown = shadowOf(app.getSystemService(NotificationManager::class.java))

    /** onCreate 가 Hilt 로 채우는 것을 여기서 채운다. */
    private fun service(queue: ImportQueue): ImportService {
        // 알림을 누르면 열 앱의 첫 화면. 이 모듈에는 없다.
        val screen = ComponentName(app, "Main")
        shadowOf(app.packageManager).addActivityIfNotPresent(screen)
        shadowOf(app.packageManager)
            .addIntentFilterForActivity(screen, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        return Robolectric.buildService(ImportService::class.java).get().also {
            it.queue = queue
            it.notifications = ImportNotification(app)
        }
    }

    private fun ImportService.ask(uri: Uri, startId: Int) {
        onStartCommand(ImportService.intent(app, listOf(uri), folderId = null, passPermission = false), 0, startId)
    }

    /** [uri] 를 가져와 달라고 하고, 다 했다며 스스로 멈출 때까지 기다린다. */
    private fun ImportService.run(uri: Uri) {
        ask(uri, startId = 1)
        finish()
    }

    private fun ImportService.finish() {
        val until = System.nanoTime() + 20_000_000_000
        while (!shadowOf(this).isStoppedBySelf && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertThat(shadowOf(this).isStoppedBySelf).isTrue()
        onDestroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `건네받은 파일을 다 가져오면 스스로 멈춘다`() {
        val queue = queue()
        service(queue).run(source("a.m4a"))
        assertThat(queue.items.value.single().status).isInstanceOf(ImportStatus.Done::class.java)
    }

    /** 하루 몫을 다 쓰고 앱이 뒤에 있을 때다. 그대로 하면 시스템이 곧 멈추고, 까닭도 앱의 문제라고 잘못 나온다. */
    @Test
    fun `포그라운드에 오르지 못하면 풀지 않고 시간 한도 탓이라고 말한다`() {
        val queue = queue()
        val service = service(queue)
        shadowOf(service).setThrowInStartForeground(ForegroundServiceStartNotAllowedException("Time limit already exhausted"))
        service.run(source("a.m4a"))
        assertThat(queue.items.value.single().status).isEqualTo(ImportStatus.Failed(ImportProblem.TIME_LIMIT))
        assertThat(decoder.starts).isEqualTo(0)
        assertThat(leftovers()).isEmpty()
        assertThat(shown.getNotification(ImportNotification.ID)).isNull()
    }

    /** 이미 오른 서비스는 다시 올려 달라는 것이 거절돼도 내려오지 않는다. */
    @Test
    fun `오른 뒤에 더 받은 파일은 다시 오르지 못해도 가져온다`() {
        val queue = queue()
        val service = service(queue)
        service.ask(source("a.m4a"), startId = 1)
        shadowOf(service).setThrowInStartForeground(ForegroundServiceStartNotAllowedException("Time limit already exhausted"))
        service.ask(source("b.m4a"), startId = 2)
        service.finish()
        assertThat(queue.items.value.map { it.status }).containsExactly(ImportStatus.Done(2_000), ImportStatus.Done(2_000))
    }

    /** 1초짜리 조각 둘을 낸다. */
    private class FakeDecoder : AudioDecoder {
        var layout = PcmLayout(48_000, 1, 0, PcmEncoding.S16)
        var laterLayout: PcmLayout? = null
        var pieces = 2
        var framesPerPiece: Int? = null
        var end = DecodeEnd.COMPLETE
        var declaredMillis: Long? = null
        var beforePiece: () -> Unit = {}
        var onPiece: (Int) -> Unit = {}
        var starts = 0
            private set

        /** 이 크기의 파일이면 이 까닭으로 실패한다. */
        var failure: Pair<Long, ImportProblem>? = null

        private fun piece(layout: PcmLayout, second: Int): ByteBuffer {
            val frames = framesPerPiece ?: layout.sampleRateHz
            val buffer = ByteBuffer.allocate(frames * layout.channels * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (frame in 0 until frames) repeat(layout.channels) {
                buffer.putShort(((second * 7 + frame * 13) % 65_536 - 32_768).toShort())
            }
            return buffer.apply { flip() }
        }

        fun monoBytes(): ByteArray = (0 until pieces).map { piece(layout, it).array() }.reduce(ByteArray::plus)

        override fun decode(source: FileDescriptor, audio: DecodedAudio, checkpoint: () -> Unit): DecodeEnd {
            starts++
            val size = FileInputStream(source).channel.size()
            failure?.let { (failingSize, problem) -> if (size == failingSize) throw ImportException(problem) }
            audio.begin(declaredMillis?.let { DeclaredLength(it * 1000, isEstimated = false) })
            audio.format(layout)
            for (index in 0 until pieces) {
                val current = if (index > 0) laterLayout ?: layout else layout
                audio.format(current)
                beforePiece()
                audio.pcm(piece(current, index), index * 1_000_000L)
                onPiece(index + 1)
                checkpoint()
            }
            return end
        }
    }
}
