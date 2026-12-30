package app.malgyeol.core.processing

import android.Manifest
import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE
import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Process
import androidx.room3.Room
import androidx.room3.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.capture.StoragePolicy
import app.malgyeol.core.audio.wav.WavWriter
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.SpareSpace
import app.malgyeol.core.database.DictionaryRepository
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.database.MalgyeolDatabase
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.EngineReport
import app.malgyeol.core.inference.ListedWord
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.processing.measure.EngineDiagnostics
import app.malgyeol.core.processing.measure.EngineMeter
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 시키거나 녹음이 끝난 뒤 줄이 어떻게 서는지. 실제로 돌리는 서비스는 시작했는지만 본다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProcessingTest {
    @get:Rule val folder = TemporaryFolder()
    private val app: Application = RuntimeEnvironment.getApplication()
    private lateinit var database: MalgyeolDatabase
    private val files by lazy { RecordingFiles(folder.newFolder("recordings")) }
    private val recordings by lazy { RecordingRepository(database, ProcessSession("시험"), files, Dispatchers.IO) }
    private val repository by lazy { ProcessingRepository(database) }
    private var canTranscribe = true
    private val settings by lazy { ProcessingSettings(folder.settingsFile("s"), engines = { canTranscribe }) }
    private val power = MutableStateFlow(Power(isPlugged = false, percent = 80))
    private val installed = MutableStateFlow(setOf(ModelRole.TRANSCRIPTION, ModelRole.DIARIZATION))
    private var chargerWaits = 0
    private var handovers = 0
    private var usableBytes = Long.MAX_VALUE
    private val maker = SpeechAudioMaker { usableBytes }
    private val refusals = CopyOnWriteArrayList<StartRefusal>()

    /** 앱에서는 이것이 앱을 죽인다. */
    private val crashes = CopyOnWriteArrayList<Throwable>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob() + CoroutineExceptionHandler { _, e -> crashes += e })
    private val watcher = CoroutineScope(Dispatchers.IO + SupervisorJob() + CoroutineExceptionHandler { _, e -> crashes += e })
    private val edits by lazy { EditRunner(SpareSpace(folder.root.resolve("spare")) { 0 }, scope) }

    private val models = object : VerifiedModels {
        override fun observe(role: ModelRole): Flow<VerifiedModel?> =
            installed.map { roles -> VerifiedModel(File("m"), role.name, "r1", "q8_0", "aaa").takeIf { role in roles } }
        override suspend fun find(role: ModelRole) = observe(role).first()
        override fun reportUnusable(role: ModelRole, model: VerifiedModel) = Unit
    }
    private val dictionary by lazy { DictionaryRepository(database, recordings, { it.length > 1 }) }
    private val leftBehind by lazy { newLeftBehind() }

    private fun newLeftBehind() = LeftBehind(repository, files, maker, Dispatchers.IO)

    /** 여기서는 돌리지 않는다. 미리 해 둔 것은 DB 에 바로 적는다. */
    private val headStart by lazy {
        val picker = Transcriber(FakeTranscriber(mutableListOf()), models, settings)
        val stages = StageRunner(
            repository, dictionary, picker, FakeDiarizer(mutableListOf()),
            EngineMeter(FakeProbe { false }), EngineDiagnostics(folder.settingsFile("d")),
        )
        val shut = object : HeadStartGate {
            override val isOpen: Flow<Boolean> = MutableStateFlow(false)
            override suspend fun awaitOpen() = awaitCancellation()
        }
        HeadStart(repository, dictionary, models, settings, picker, stages, maker, files, leftBehind, shut, EngineTurn(), Dispatchers.IO)
    }

    /** 배터리를 볼 때마다 부른다. 저절로 전사할지 정하는 도중에 무엇이 바뀌었을 때를 만든다. */
    private var onPowerRead: suspend () -> Unit = {}

    private val processing by lazy { newProcessing(leftBehind) }

    /** 앱을 다시 켜면 [LeftBehind] 부터 새로 생긴다. */
    private fun newProcessing(leftBehind: LeftBehind, context: Context = app) =
        Processing(
            context, repository, settings, models,
            object : PowerMonitor {
                override val power: Flow<Power> = flow {
                    onPowerRead()
                    emit(this@ProcessingTest.power.value)
                }
            },
            object : ChargerWait {
                override fun schedule() {
                    chargerWaits++
                }
            },
            object : QueueHandover {
                override fun schedule() {
                    handovers++
                }
            },
            leftBehind, headStart,
            ProcessingNotification(app), edits, maker, files, Dispatchers.IO, scope,
        )

    @Before
    fun setUp() {
        database = Room.databaseBuilder<MalgyeolDatabase>(app, folder.root.resolve("test.db").path)
            .setDriver(BundledSQLiteDriver()).build()
    }

    @After
    fun tearDown() {
        watcher.cancel()
        database.close()
    }

    /** 녹음 하나를 끝냈다. 돌려주는 것은 그 녹음의 상태와, 처리 서비스를 시작했는지. */
    private suspend fun record(id: String, whileRecording: suspend () -> Unit = {}): Pair<ProcessingStatus, Boolean> {
        save(id, whileRecording)
        processing.onRecorded(id)
        settle()
        return status(id) to isServiceStarted()
    }

    /** 끝맺은 녹음의 행. */
    private suspend fun save(id: String, whileRecording: suspend () -> Unit = {}) {
        recordings.begin(NewRecording(id, "제목", 0, null, 48_000, 1))
        whileRecording()
        recordings.finishOrDiscard(id, frames = 1, durationMillis = 1, sizeBytes = 1)
    }

    /** 시킨 일이 끝날 때까지 기다린다. */
    private suspend fun settle() = scope.coroutineContext.job.children.forEach { it.join() }

    private suspend fun status(id: String) = repository.observeStatus(id).first()

    /** 앞서 물은 뒤로 처리 서비스를 시작했는가. */
    private fun isServiceStarted() = shadowOf(app).nextStartedService != null

    private fun waitsForCharger(status: ProcessingStatus) = status is ProcessingStatus.Paused && status.reason == PauseReason.CHARGER

    private fun waitsForModel(status: ProcessingStatus) = status is ProcessingStatus.Paused && status.reason == PauseReason.MODEL

    /** 앞선 판에서는 녹음만 되는 휴대폰에서도 켤 수 있었다. 이제 그런 휴대폰에는 끄는 단추가 없다. */
    @Test
    fun `녹음만 되는 휴대폰에서는 전에 켠 저절로 전사하기가 모델을 기다리지 않는다`() = runBlocking<Unit> {
        installed.value = emptySet()
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        assertThat(waitsForModel(record("앞선 판에서 녹음한 것").first)).isTrue()

        canTranscribe = false
        watcher.launch { processing.decideWhenModelIsReady() }
        withTimeout(20_000) { repository.observeStatus("앞선 판에서 녹음한 것").first { it == ProcessingStatus.None } }
        settle()
        assertThat(record("새로 녹음한 것")).isEqualTo(ProcessingStatus.None to false)
        assertThat(handovers + chargerWaits).isEqualTo(0)
    }

    @Test
    fun `고르기 전에는 저절로 전사하지 않는다`() = runBlocking<Unit> {
        assertThat(record("a")).isEqualTo(ProcessingStatus.None to false)
        assertThat(chargerWaits).isEqualTo(0)
    }

    @Test
    fun `항상으로 두면 바로 시작하고 배터리가 적으면 충전기를 기다린다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        val (status, isStarted) = record("a")
        assertThat(status).isInstanceOf(ProcessingStatus.Queued::class.java)
        assertThat(isStarted).isTrue()
        repository.cancel("a", 0)

        power.value = Power(isPlugged = false, percent = 20)
        val (held, isStartedWhileLow) = record("b")
        assertThat(waitsForCharger(held)).isTrue()
        assertThat(isStartedWhileLow).isFalse()
        assertThat(chargerWaits).isEqualTo(1)
    }

    @Test
    fun `충전할 때로 두면 충전기를 꽂고 있어도 시스템의 작업에 맡긴다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.CHARGING)
        power.value = Power(isPlugged = true, percent = 100)
        val (status, isStarted) = record("a")
        assertThat(waitsForCharger(status)).isTrue()
        assertThat(isStarted).isFalse()
        assertThat(chargerWaits).isEqualTo(1)
    }

    @Test
    fun `화자 모델만 없으면 글이라도 옮긴다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        installed.value = setOf(ModelRole.TRANSCRIPTION)
        assertThat(record("a").first).isInstanceOf(ProcessingStatus.Queued::class.java)
        // 그 사이 모델을 설치하면 화자까지 나눈다.
        assertThat(repository.hasDiarization("a")).isTrue()
    }

    /** 전사 모델 없이, 저절로 전사하기를 켜 두고 [ids] 를 차례로 녹음했다. */
    private suspend fun recordWithoutModel(vararg ids: String, choice: AutoTranscription = AutoTranscription.ALWAYS) {
        installed.value = setOf(ModelRole.DIARIZATION)
        settings.setAutoTranscription(choice)
        ids.forEach { assertThat(waitsForModel(record(it).first)).isTrue() }
        assertThat(isServiceStarted()).isFalse()
        assertThat(repository.next()).isNull()
    }

    private fun installModel() = installed.update { it + ModelRole.TRANSCRIPTION }

    /** 앱이 떠 있는 동안 늘 도는 것. */
    private fun watch(processing: Processing = this.processing) = watcher.launch { processing.decideWhenModelIsReady() }

    /** 다른 데서 저절로 바뀌기를 기다린다. */
    private suspend fun awaitStatus(id: String, isIt: (ProcessingStatus) -> Boolean) {
        withTimeout(10_000) { repository.observeStatus(id).first(isIt) }
        settle()
    }

    private suspend fun awaitQueued(id: String) = awaitStatus(id) { it is ProcessingStatus.Queued }

    @Test
    fun `모델 없이 끝난 녹음은 모델이 준비되면 녹음한 차례대로 줄에 선다`() = runBlocking<Unit> {
        save("켜기 전") // 저절로 전사하기로 하기 전에 있던 녹음
        watch()
        recordWithoutModel("나", "가")

        installModel()
        awaitQueued("나")
        assertThat(isServiceStarted()).isTrue()
        assertThat(checkNotNull(repository.next()).recordingId).isEqualTo("나")
        repository.cancel("나", now = 1)
        assertThat(checkNotNull(repository.next()).recordingId).isEqualTo("가")
        assertThat(status("켜기 전")).isEqualTo(ProcessingStatus.None)
        assertThat(crashes).isEmpty()
    }

    @Test
    fun `모델이 준비됐을 때도 그때 고른 것과 배터리를 본다`() = runBlocking<Unit> {
        watch()
        recordWithoutModel("a", "b", choice = AutoTranscription.CHARGING)
        settings.changeDefaults { copy(language = SpokenLanguage.ENGLISH) }
        installModel()
        awaitStatus("b", ::waitsForCharger)
        assertThat(waitsForCharger(status("a"))).isTrue()
        assertThat(checkNotNull(repository.nextHeld(PauseReason.CHARGER))).isEqualTo("a")
        assertThat(repository.run("a", RunStage.TRANSCRIBE)!!.language).isEqualTo("en")
        assertThat(chargerWaits).isAtLeast(1)
        assertThat(isServiceStarted()).isFalse()

        recordWithoutModel("c")
        power.value = Power(isPlugged = false, percent = 15)
        installModel()
        awaitStatus("c", ::waitsForCharger)
    }

    @Test
    fun `모델을 기다리는 동안 저절로 전사하기를 끄거나 멈추면 하지 않는다`() = runBlocking<Unit> {
        watch()
        recordWithoutModel("끔")
        settings.setAutoTranscription(AutoTranscription.OFF)
        awaitStatus("끔") { it == ProcessingStatus.None } // 모델이 오기를 기다리지 않는다

        recordWithoutModel("멈춤", "남음")
        processing.cancel("멈춤")
        settle()
        installModel()
        awaitQueued("남음")
        listOf("끔", "멈춤").forEach { assertThat(status(it)).isEqualTo(ProcessingStatus.None) }
    }

    @Test
    fun `모델을 기다리다 앱을 다시 켜도 남아 있고, 그 사이 준비됐으면 바로 줄에 선다`() = runBlocking<Unit> {
        recordWithoutModel("a")
        val second = newProcessing(newLeftBehind())
        val watching = watch(second)
        second.onAppVisible()
        settle()
        assertThat(waitsForModel(status("a"))).isTrue()
        assertThat(isServiceStarted()).isFalse()

        watching.cancel()
        installModel()
        watch(newProcessing(newLeftBehind()))
        awaitQueued("a")
        assertThat(isServiceStarted()).isTrue()
    }

    @Test
    fun `저절로 할지 정하는 도중에 멈춘 녹음을 되살리지 않는다`() = runBlocking<Unit> {
        recordWithoutModel("앞", "멈춤")
        onPowerRead = { // 「앞」을 정하는 사이에
            onPowerRead = {}
            processing.cancel("멈춤")
            delay(300)
        }
        watch()
        installModel()
        awaitQueued("앞")
        awaitStatus("멈춤") { it is ProcessingStatus.None || it is ProcessingStatus.Cancelled }
        assertThat(checkNotNull(repository.next()).recordingId).isEqualTo("앞")
    }

    @Test
    fun `앱이 뒤에 있을 때 모델이 준비되면 줄을 시스템의 작업에 맡긴다`() = runBlocking<Unit> {
        val behind = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? = throw ForegroundServiceStartNotAllowedException("뒤에 있다")
        }
        recordWithoutModel("a")
        watch(newProcessing(leftBehind, behind))
        installModel()
        awaitQueued("a")
        assertThat(handovers).isEqualTo(1)
        assertThat(crashes).isEmpty()
    }

    @Test
    fun `모델이 없는 것을 보고 적는 사이에 준비돼도 놓치지 않는다`() = runBlocking<Unit> {
        installed.value = emptySet()
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        watch()
        onPowerRead = {
            onPowerRead = {}
            installModel()
            delay(300) // 지켜보던 쪽이 먼저 움직인다
        }
        processing.onRecorded("a".also { save(it) })
        awaitQueued("a")
        assertThat(isServiceStarted()).isTrue()
    }

    @Test
    fun `미리 한 것이 있는데 모델이 없어졌으면 다시 준비됐을 때 거기서 잇는다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        watch()
        val (status, _) = record("a") { startEarly("a"); installed.value = emptySet() }
        assertThat(waitsForModel(status)).isTrue()
        installModel()
        awaitQueued("a")
        assertThat(transcribed("a")).isEqualTo(160_000)

        val (_, _) = record("b") { startEarly("b"); installed.value = emptySet() }
        processing.cancel("b") // 한 것이 있으면 멈춘 자리를 남긴다
        settle()
        assertThat(status("b")).isInstanceOf(ProcessingStatus.Cancelled::class.java)
    }

    /** 녹음하는 동안 10초를 미리 전사했다. */
    private suspend fun startEarly(id: String, words: List<ListedWord> = emptyList()) {
        repository.startWhileRecording(id, settings.defaults.first().toOptions(), now = 0)
        val run = checkNotNull(repository.run(id, RunStage.TRANSCRIBE))
        repository.saveWords(run.id, words)
        repository.savePieces(run.id, emptyList(), nextSample = 160_000, Placement(ComputeDevice.NPU, null), now = 0)
    }

    private suspend fun statusOf(id: String) = repository.observeStatus(id).first()

    private suspend fun transcribed(id: String) = repository.run(id, RunStage.TRANSCRIBE)?.processedSamples

    @Test
    fun `녹음하면서 미리 한 것이 있으면 거기서 잇고, 고른 것이나 단어장이 그새 바뀌었으면 처음부터 한다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        val (status, isStarted) = record("그대로") { startEarly("그대로") }
        assertThat(status).isInstanceOf(ProcessingStatus.Queued::class.java)
        assertThat(isStarted).isTrue()
        assertThat(transcribed("그대로")).isEqualTo(160_000)

        record("화자") { startEarly("화자"); settings.changeDefaults { copy(hasSpeakers = false) } }
        assertThat(transcribed("화자")).isEqualTo(0)
        assertThat(repository.hasDiarization("화자")).isFalse()

        record("다시 듣기") { startEarly("다시 듣기"); settings.changeDefaults { copy(rehearsMissed = true) } }
        assertThat(transcribed("다시 듣기")).isEqualTo(0)
        assertThat(repository.options("다시 듣기")!!.rehearsMissed).isTrue()

        record("단어") { startEarly("단어"); dictionary.save(Term(0, "Figma", emptyList(), null)) }
        assertThat(transcribed("단어")).isEqualTo(0)
        record("같은 단어") { startEarly("같은 단어", dictionary.listedFor("같은 단어")) }
        assertThat(transcribed("같은 단어")).isEqualTo(160_000)
    }

    @Test
    fun `미리 한 뒤에 배터리가 줄었으면 충전기를 기다렸다 잇고, 저절로 하지 않기로 했으면 멈춰 둔다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        val (held, isStarted) = record("a") { startEarly("a"); power.value = Power(isPlugged = false, percent = 15) }
        assertThat(waitsForCharger(held)).isTrue()
        assertThat(isStarted).isFalse()
        assertThat(chargerWaits).isEqualTo(1)
        assertThat(transcribed("a")).isEqualTo(160_000)

        val (stopped, _) = record("b") { startEarly("b"); settings.setAutoTranscription(AutoTranscription.OFF) }
        assertThat(stopped).isInstanceOf(ProcessingStatus.Cancelled::class.java)
        assertThat(isServiceStarted()).isFalse()
        processing.resume("b")
        settle()
        assertThat(transcribed("b")).isEqualTo(160_000)
        assertThat(isServiceStarted()).isTrue()
    }

    @Test
    fun `녹음하다 앱이 죽었으면 되살린 뒤에야 하던 것을 잇는다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        recordings.begin(NewRecording("a", "제목", 0, null, 48_000, 1))
        startEarly("a")
        processing.onAppVisible()
        settle()
        assertThat(isServiceStarted()).isFalse()

        recordings.finishOrDiscard("a", frames = 1, durationMillis = 1, sizeBytes = 1, isRecovered = true)
        processing.decideHeadStarts()
        settle()
        assertThat(isServiceStarted()).isTrue()
        assertThat(checkNotNull(repository.next()).processedSamples).isEqualTo(160_000)
    }

    @Test
    fun `되살린 녹음도 끝난 녹음과 똑같이 지금 고른 것과 배터리를 보고 정한다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        save("그대로") { startEarly("그대로") }
        assertThat(repository.next()).isNull() // 끝났어도 정하기 전에는 줄에 서지 않는다
        processing.onAppVisible() // 끝나자마자 앱이 죽어 정하지 못했으면 앱을 열 때 정한다
        settle()
        assertThat(statusOf("그대로")).isInstanceOf(ProcessingStatus.Queued::class.java)

        suspend fun recover(id: String, change: suspend () -> Unit) {
            recordings.begin(NewRecording(id, "제목", 0, null, 48_000, 1))
            startEarly(id)
            change()
            recordings.finishOrDiscard(id, frames = 1, durationMillis = 1, sizeBytes = 1, isRecovered = true)
            processing.decideHeadStarts()
            settle()
        }
        recover("영어") { settings.changeDefaults { copy(language = SpokenLanguage.ENGLISH) } }
        assertThat(transcribed("영어")).isEqualTo(0)
        assertThat(repository.run("영어", RunStage.TRANSCRIBE)!!.language).isEqualTo("en")
        recover("충전기") { settings.setAutoTranscription(AutoTranscription.CHARGING) }
        assertThat(waitsForCharger(statusOf("충전기"))).isTrue()
        recover("안 함") { settings.setAutoTranscription(AutoTranscription.OFF) }
        assertThat(statusOf("안 함")).isInstanceOf(ProcessingStatus.Cancelled::class.java)
    }

    @Test
    fun `미리 한 뒤에 장치를 바꿨으면 앞뒤가 섞이지 않게 처음부터 한다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        installed.value += ModelRole.NPU_ENCODER
        val npu = checkNotNull(models.find(ModelRole.NPU_ENCODER))
        suspend fun early(id: String, change: suspend () -> Unit): Long? {
            record(id) {
                startEarly(id)
                val opened = EngineEvent.Started(EngineReport("q8_0", "ggml", "설정", "CPU"), npu)
                repository.setEngine(repository.run(id, RunStage.TRANSCRIBE)!!.id, npu, opened, now = 0)
                change()
            }
            return transcribed(id)
        }
        assertThat(early("그대로") {}).isEqualTo(160_000)
        assertThat(early("CPU") { settings.setTranscriptionDevice(ComputeDevice.CPU) }).isEqualTo(0)
        settings.setTranscriptionDevice(ComputeDevice.NPU)
        assertThat(early("지움") { installed.value -= ModelRole.NPU_ENCODER }).isEqualTo(0)
    }

    @Test
    fun `직접 시작할 때도 시작할 때 고르지 않는 것은 설정에서 고른 대로 한다`() = runBlocking<Unit> {
        settings.changeDefaults { TranscriptDefaults(SpokenLanguage.ENGLISH, TranscriptStyle.VERBATIM, hasSpeakers = false, rehearsMissed = true) }
        save("a")
        usableBytes = 0 // 잃을 것이 없는 첫 전사는 줄을 세운다. 모자라면 처리기가 까닭과 함께 실패로 남긴다.
        processing.start("a", StartChoice(TranscriptStyle.CLEAN, usesWords = false), refusals::add)
        settle()
        assertThat(repository.options("a"))
            .isEqualTo(TranscriptOptions("en", TranscriptStyle.CLEAN, hasSpeakers = false, usesWords = false, rehearsMissed = true))
        assertThat(refusals).isEmpty()
    }

    @Test
    fun `다시 전사해도 실패할 것이 뻔하면 앞서 만든 것을 지우지 않고 까닭을 알린다`() = runBlocking<Unit> {
        addSound("a")
        repository.enqueue("a", TranscriptOptions(), now = 0)
        val made = checkNotNull(repository.next()).id // 글과 고친 것이 모두 여기에 매여 있어 함께 지워진다.
        run("UPDATE processing_runs SET state = 'DONE'")
        val restart = { processing.start("a", StartChoice(TranscriptStyle.CLEAN), refusals::add) }

        // 앞선 프로세스가 만들어 둔 소리는 시작하면서 치우므로 있는 것으로 치지 않는다.
        usableBytes = maker.make(files.audio("a"), files.speech("a")).totalSamples * 4
        restart()
        settle()
        assertThat(refusals).containsExactly(StartRefusal(EngineFailure.STORAGE_FULL, shortBytes = StoragePolicy.RESERVE_BYTES + 44))
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
        assertThat(repository.observeRun(made).first()).isNotNull()
        assertThat(isServiceStarted()).isFalse()

        usableBytes = Long.MAX_VALUE
        refusals.clear()
        val sound = files.audio("a").readBytes()
        files.audio("a").writeBytes(ByteArray(10))
        restart()
        settle()
        assertThat(refusals).containsExactly(StartRefusal(EngineFailure.AUDIO_UNREADABLE))
        assertThat(repository.observeRun(made).first()).isNotNull()

        refusals.clear()
        files.audio("a").writeBytes(sound)
        installed.value = setOf(ModelRole.DIARIZATION)
        restart()
        settle()
        assertThat(refusals).containsExactly(StartRefusal(EngineFailure.MODEL_MISSING))
        assertThat(repository.observeRun(made).first()).isNotNull()

        refusals.clear()
        installed.value = setOf(ModelRole.TRANSCRIPTION)
        restart()
        settle()
        assertThat(refusals).isEmpty()
        assertThat(repository.observeRun(made).first()).isNull()
        assertThat(status("a")).isInstanceOf(ProcessingStatus.Queued::class.java)
        assertThat(isServiceStarted()).isTrue()
        assertThat(edits.hasFailed.value).isFalse()
    }

    /** 1초짜리 소리가 있는 녹음. */
    private suspend fun addSound(id: String) {
        save(id)
        files.directory(id).mkdirs()
        val format = PcmFormat(48_000)
        WavWriter.create(files.audio(id), format).run { append(ByteArray(format.bytesPerSecond), format.bytesPerSecond); finish() }
    }

    @Test
    fun `시킨 것을 적지 못하면 죽지 않고 알린다`() = runBlocking<Unit> {
        addSound("a")
        repository.enqueue("a", TranscriptOptions(), now = 0, holdFor = PauseReason.CHARGER)
        val start = { processing.start("a", StartChoice(TranscriptStyle.CLEAN), refusals::add) }
        val asked = listOf(start, { processing.resume("a") }, { processing.separateSpeakers("a") }, { processing.cancel("a") })
        for (ask in asked) {
            fillDisk()
            ask()
            settle()
            freeDisk()
            assertThat(edits.hasFailed.value).isTrue()
            edits.acknowledgeFailure()
            assertThat(waitsForCharger(status("a"))).isTrue()
        }
        assertThat(isServiceStarted()).isFalse()

        // 자동 전사도 사람이 켜 둔 것이다. 녹음이 끝난 때를 놓치면 저절로 다시 하지 않는다.
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        fillDisk()
        assertThat(record("b")).isEqualTo(ProcessingStatus.None to false)
        freeDisk()
        assertThat(edits.hasFailed.value).isTrue()
        edits.acknowledgeFailure()

        start()
        settle()
        assertThat(edits.hasFailed.value).isFalse()
        assertThat(status("a")).isInstanceOf(ProcessingStatus.Queued::class.java)
        assertThat(isServiceStarted()).isTrue()
        assertThat(crashes).isEmpty()
    }

    @Test
    fun `앱이 죽어 멈춘 전사를 잇지 못하면 말없이 두었다가 다음에 앱을 볼 때 잇는다`() = runBlocking<Unit> {
        save("a")
        repository.enqueue("a", TranscriptOptions(), now = 0)
        run("UPDATE processing_runs SET state = 'RUNNING' WHERE stage = 'TRANSCRIBE'")
        fillDisk()
        processing.onAppVisible()
        settle()
        assertThat(status("a")).isInstanceOf(ProcessingStatus.Running::class.java)
        freeDisk()
        processing.onAppVisible()
        settle()
        assertThat(status("a")).isInstanceOf(ProcessingStatus.Queued::class.java)
        assertThat(isServiceStarted()).isTrue()
        assertThat(edits.hasFailed.value).isFalse()
        assertThat(crashes).isEmpty()
    }

    /** 처리 상태를 더 적을 수 없게 한다. */
    private suspend fun fillDisk() = CHANGES.forEach {
        run("CREATE TRIGGER full_$it BEFORE $it ON processing_runs BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END")
    }

    private suspend fun freeDisk() = CHANGES.forEach { run("DROP TRIGGER full_$it") }

    private suspend fun run(sql: String) = database.useWriterConnection { connection -> connection.usePrepared(sql) { it.step() } }

    @Test
    fun `알림은 개수만 말한다`() {
        val (title, body) = settledText(mapOf(Settled.DONE to 2, Settled.WAITS_FOR_CHARGER to 1), app.resources)
        assertThat(title).isEqualTo(R.string.processing_done)
        assertThat(body).isEqualTo("녹음 2개를 글로 옮겼어요.\n녹음 1개는 충전기를 꽂으면 이어서 할게요.")
        assertThat(settledText(mapOf(Settled.FAILED to 1), app.resources).first).isEqualTo(R.string.processing_failed)
        assertThat(settledText(mapOf(Settled.DONE_WITHOUT_SPEAKERS to 1), app.resources))
            .isEqualTo(R.string.processing_done to "녹음 1개는 글만 옮겼어요. 화자 나누기 모델이 없어 화자는 나누지 못했어요.")
    }

    @Test
    fun `충전기를 기다리던 녹음이 끝나면 끝난 것만 알리고, 앱을 열면 거둔다`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app.addLaunchScreen()
        // 앱의 화면이 뒤로 갔다.
        val background = RunningAppProcessInfo(app.packageName, Process.myPid(), null).apply { importance = IMPORTANCE_SERVICE }
        shadowOf(app.getSystemService(ActivityManager::class.java)).setProcesses(listOf(background))
        val shown = shadowOf(app.getSystemService(NotificationManager::class.java))
        val notifications = ProcessingNotification(app)
        notifications.showSettled("a", Settled.WAITS_FOR_CHARGER)
        notifications.showSettled("a", Settled.DONE)
        assertThat(shown.allNotifications.single().extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            .isEqualTo("녹음 1개를 글로 옮겼어요.")
        notifications.clearSettled()
        assertThat(shown.allNotifications).isEmpty()
    }

    @Test
    fun `잇달아 바꾼 설정이 서로를 되돌리지 않는다`() = runBlocking<Unit> {
        settings.changeDefaults { copy(style = TranscriptStyle.CLEAN) }
        settings.changeDefaults { copy(hasSpeakers = false) }
        settings.changeDefaults { copy(rehearsMissed = true) }
        assertThat(settings.defaults.first())
            .isEqualTo(TranscriptDefaults(SpokenLanguage.KOREAN, TranscriptStyle.CLEAN, hasSpeakers = false, rehearsMissed = true))
    }

    private companion object {
        val CHANGES = listOf("INSERT", "UPDATE", "DELETE")
    }
}
