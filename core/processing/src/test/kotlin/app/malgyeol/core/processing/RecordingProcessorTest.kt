package app.malgyeol.core.processing

import android.database.SQLException
import androidx.room3.Room
import androidx.room3.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.wav.WavWriter
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.ClockReading
import app.malgyeol.core.database.DictionaryRepository
import app.malgyeol.core.database.MalgyeolDatabase
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.TranscriptRepository
import app.malgyeol.core.database.Trash
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.inference.Attribution
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.DiarizationEngine
import app.malgyeol.core.inference.DiarizationRequest
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.EngineReport
import app.malgyeol.core.inference.ListedWord
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.RecognizedWord
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.SpeakerActivity
import app.malgyeol.core.inference.SpeakerAttributor
import app.malgyeol.core.inference.SpokenUtterance
import app.malgyeol.core.inference.TranscriptPiece
import app.malgyeol.core.inference.TranscriptionEngine
import app.malgyeol.core.inference.TranscriptionRequest
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.inference.WordSpeaker
import app.malgyeol.core.processing.measure.DeviceProbe
import app.malgyeol.core.processing.measure.EngineDiagnostics
import app.malgyeol.core.processing.measure.EngineMeter
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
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
import org.robolectric.annotation.Config

/** 엔진만 가짜다. DB, 녹음 파일, 소리 변환은 앱과 같은 것을 쓴다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingProcessorTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MalgyeolDatabase
    private lateinit var files: RecordingFiles
    private val recordings by lazy { RecordingRepository(database, ProcessSession("시험"), files, Dispatchers.IO) }
    private val processing by lazy { ProcessingRepository(database) }
    private val transcripts by lazy { TranscriptRepository(database) }
    private val dictionary by lazy { DictionaryRepository(database, recordings, { it.length > 1 }) }

    private val log = CopyOnWriteArrayList<String>()
    private val speech = MutableStateFlow<VerifiedModel?>(VerifiedModel(File("asr.gguf"), "asr", "r1", "q8_0", "aaa"))
    private val voices = MutableStateFlow<VerifiedModel?>(VerifiedModel(File("diar.gguf"), "diar", "r1", "bf16", "bbb"))
    private val npu = MutableStateFlow<VerifiedModel?>(null)
    private val gate = MutableStateFlow<PauseReason?>(null)
    private val saved by lazy { folder.settingsFile("s") }
    private val settings by lazy { ProcessingSettings(saved, usable = TRANSCRIPTION_DEVICES.toSet()) }
    private val maker = SpeechAudioMaker { Long.MAX_VALUE }
    private val transcriber = FakeTranscriber(log)
    private val diarizer = FakeDiarizer(log)

    @Before
    fun setUp() {
        files = RecordingFiles(folder.newFolder("recordings"))
        database = Room.databaseBuilder<MalgyeolDatabase>(
            RuntimeEnvironment.getApplication(), folder.root.resolve("test.db").path,
        ).setDriver(BundledSQLiteDriver()).build()
    }

    @After
    fun tearDown() = database.close()

    private val models = object : VerifiedModels {
        override fun observe(role: ModelRole): Flow<VerifiedModel?> = when (role) {
            ModelRole.TRANSCRIPTION -> speech
            ModelRole.NPU_ENCODER -> npu
            ModelRole.DIARIZATION -> voices
        }
        override suspend fun find(role: ModelRole) = observe(role).first()
        override fun reportUnusable(role: ModelRole, model: VerifiedModel) {
            log += "못 엶 ${model.id}"
        }
    }

    private val deviceGate = object : ProcessingGate {
        override val blockedBy: Flow<PauseReason?> = gate
    }

    /**
     * 앱을 새로 켠 것과 같다. 상태는 DB 와 파일에만 있다.
     *
     * @param quietFor 뜨거워 쉬는 것을 이만큼은 적지 않는다.
     */
    private fun processor(quietFor: Duration = Duration.ZERO) = RecordingProcessor(
        processing, models,
        StageRunner(processing, dictionary, Transcriber(transcriber, models, settings), diarizer, EngineMeter(FakeProbe { transcriber.isOpen || diarizer.isOpen }), diagnostics),
        FakeAttributor, maker, files,
        LeftBehind(processing, files, maker, Dispatchers.IO),
        deviceGate, RestStop(processing, deviceGate, quietFor),
        object : ChargerWait {
            override fun schedule() {
                log += "충전 기다림"
            }
        },
        EngineTurn(), Dispatchers.IO,
    )

    private val diagnostics by lazy { EngineDiagnostics(folder.settingsFile("d")) }

    /** 녹음을 만들어 줄을 세운다. 가짜 엔진은 1초를 한 조각으로 본다. */
    private suspend fun enqueue(id: String, options: TranscriptOptions = TranscriptOptions(), seconds: Int = 5) {
        val format = PcmFormat(48_000)
        files.directory(id).mkdirs()
        val bytes = ByteArray(seconds * format.bytesPerSecond) { (it * 7).toByte() }
        WavWriter.create(files.audio(id), format).run { append(bytes, bytes.size); finish() }
        recordings.begin(NewRecording(id, id, 0, null, 48_000, 1))
        recordings.finishOrDiscard(id, seconds * 48_000L, seconds * 1_000L, files.audio(id).length())
        processing.enqueue(id, options, now = 0)
    }

    private suspend fun status(id: String) = processing.observeStatus(id).first()

    private suspend fun awaitStatus(id: String, wanted: (ProcessingStatus) -> Boolean) =
        withTimeout(20_000) { processing.observeStatus(id).first(wanted) }

    /** [progress] 까지 풀고 쉬기 시작했는데 「전사 중」으로 적혀 있을 때까지 기다린다. 녹음을 지켜보는 것 말고 하나가 더 문을 보고 있으면 쉬는 것이다. */
    private suspend fun awaitQuietRest(id: String, progress: Float) {
        awaitStatus(id) { it == ProcessingStatus.Running(RunStage.TRANSCRIBE, progress) }
        withTimeout(20_000) { gate.subscriptionCount.first { it == 2 } }
    }

    /** 견줄 수 있도록 DB 번호를 뺀 결과 전부. */
    private suspend fun result(id: String): List<Any> {
        val transcript = transcripts.observe(id).first()
        return transcript.lines.map { line -> listOf(line.startMillis, line.endMillis, line.text, line.words) } +
            processing.activity(diarizeRun(id)).toList().map { listOf(it.firstFrame, it.probabilities.toList()) }
    }

    private suspend fun diarizeRun(id: String): Long {
        // 녹음마다 단계가 둘이고 화자 분리의 id 가 뒤다.
        var last = 0L
        for (runId in 1L..50L) if (processing.observeRun(runId).first()?.recordingId == id) last = runId
        return last
    }

    @Test
    fun `전사 모델을 내린 뒤에 화자 분리 모델을 올린다`() = runBlocking<Unit> {
        enqueue("a")
        processor().drain()
        assertThat(log).containsExactly(
            "전사 열기 0", "전사 닫기", "분리 열기 0", "분리 닫기",
        ).inOrder()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
        val transcript = transcripts.observe("a").first()
        assertThat(transcript.lines.joinToString(" ") { it.text }).isEqualTo("w0 w1 w2 w3 w4")
        assertThat(transcript.speakers).hasSize(2)
        assertThat(files.speech("a").exists()).isFalse()
    }

    @Test
    fun `어느 조각에서 앱이 죽어도 이어서 끝낸 결과가 한 번에 끝낸 것과 같다`() = runBlocking<Unit> {
        enqueue("기준")
        processor().drain()
        val expected = result("기준")

        for (stage in RunStage.entries) for (chunk in 0..4) {
            val id = "$stage-$chunk"
            enqueue(id)
            val engine = if (stage == RunStage.TRANSCRIBE) transcriber else diarizer
            engine.hangAfter = chunk
            log.clear()
            val process = launch(Dispatchers.Default) { processor().drain() }
            withTimeout(20_000) { engine.hung.await() }
            // 프로세스가 사라진 것과 같다. 정리하는 코드가 DB 에 아무것도 적지 않아야 한다.
            process.cancelAndJoin()
            assertThat(status(id)).isInstanceOf(ProcessingStatus.Running::class.java)

            engine.reset()
            processing.requeueLeftBehind(now = 1)
            processor().drain()
            assertThat(status(id)).isEqualTo(ProcessingStatus.Done())
            assertThat(log.filter { "열기" in it }.drop(if (stage == RunStage.TRANSCRIBE) 1 else 2).first())
                .endsWith(" ${chunk * 16_000L}")
            assertThat(result(id)).isEqualTo(expected)
        }
    }

    @Test
    fun `취소하면 엔진이 멈추고 이어서 하면 저장한 자리부터 간다`() = runBlocking<Unit> {
        enqueue("a")
        transcriber.hangAfter = 2
        val process = launch(Dispatchers.Default) { processor().drain() }
        withTimeout(20_000) { transcriber.hung.await() }
        processing.cancel("a", now = 1)
        withTimeout(20_000) { process.join() } // 취소하면 줄을 비우고 스스로 끝난다
        assertThat(log).containsExactly("전사 열기 0", "전사 닫기").inOrder()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Cancelled(RunStage.TRANSCRIBE, 0.4f))
        assertThat(files.speech("a").exists()).isFalse()

        transcriber.reset()
        processing.resume("a", now = 2)
        processor().drain()
        assertThat(log[2]).isEqualTo("전사 열기 32000")
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
    }

    @Test
    fun `뜨거우면 조각 사이에서 쉬고 식으면 잇는다`() = runBlocking<Unit> {
        enqueue("a")
        transcriber.onChunk = { if (it == 1) gate.value = PauseReason.HEAT }
        val process = launch(Dispatchers.Default) { processor().drain() }
        awaitStatus("a") { it == ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0.4f, PauseReason.HEAT) }
        assertThat(transcriber.made).isEqualTo(2) // 쉬는 동안 다음 조각을 만들지 않았다
        gate.value = null
        withTimeout(20_000) { process.join() }
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
        assertThat(log.count { it.startsWith("전사 열기") }).isEqualTo(1) // 잠깐 쉬는 것이라 모델을 내리지 않는다
    }

    @Test
    fun `하던 중에 잠깐 쉬는 것은 쉬되 쉰다고 적지 않는다`() = runBlocking<Unit> {
        enqueue("a")
        val seen = CopyOnWriteArrayList<ProcessingStatus>()
        val watching = launch(Dispatchers.Default) { processing.observeStatus("a").collect { seen += it } }
        transcriber.onChunk = { if (it == 1) gate.value = PauseReason.HEAT }
        val process = launch(Dispatchers.Default) { processor(quietFor = 1.minutes).drain() }
        awaitQuietRest("a", 0.4f)
        delay(300)
        assertThat(transcriber.made).isEqualTo(2)
        gate.value = null
        withTimeout(20_000) { process.join() }
        watching.cancelAndJoin()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
        assertThat(seen.filterIsInstance<ProcessingStatus.Paused>()).isEmpty()
    }

    @Test
    fun `하던 중에 오래 쉬면 그때 적고, 이으면 되돌린다`() = runBlocking<Unit> {
        enqueue("a")
        transcriber.onChunk = { if (it == 1) gate.value = PauseReason.HEAT }
        transcriber.hangAfter = 2
        val process = launch(Dispatchers.Default) { processor(quietFor = 200.milliseconds).drain() }
        awaitStatus("a") { it == ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0.4f, PauseReason.HEAT) }
        gate.value = null
        withTimeout(20_000) { transcriber.hung.await() }
        awaitStatus("a") { it == ProcessingStatus.Running(RunStage.TRANSCRIBE, 0.4f) }
        process.cancelAndJoin()
    }

    @Test
    fun `조용히 쉬는 중에도 녹음이 끼어들거나 배터리가 모자라면 바로 물러난다`() = runBlocking<Unit> {
        enqueue("a")
        transcriber.onChunk = { if (it == 1) gate.value = PauseReason.HEAT }
        val processor = processor(quietFor = 1.minutes)
        val process = launch(Dispatchers.Default) { processor.drain() }
        awaitQuietRest("a", 0.4f)
        gate.value = PauseReason.RECORDING
        withTimeout(20_000) { while ("전사 닫기" !in log) delay(10) }
        awaitStatus("a") { it is ProcessingStatus.Paused && it.reason == PauseReason.RECORDING }

        // 녹음이 끝났는데 아직 뜨겁다. 「녹음하는 동안 쉰다」고 남겨 두지 않는다.
        gate.value = PauseReason.HEAT
        awaitStatus("a") { it is ProcessingStatus.Paused && it.reason == PauseReason.HEAT }
        transcriber.onChunk = { if (it == 3) gate.value = PauseReason.HEAT }
        gate.value = null
        awaitQuietRest("a", 0.8f)
        gate.value = PauseReason.CHARGER
        withTimeout(20_000) { process.join() }
        assertThat(status("a")).isEqualTo(ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0.8f, PauseReason.CHARGER))
    }

    @Test
    fun `시작하기 전부터 뜨거우면 쉰다고 바로 적는다`() = runBlocking<Unit> {
        enqueue("a")
        gate.value = PauseReason.HEAT
        val process = launch(Dispatchers.Default) { processor(quietFor = 1.minutes).drain() }
        awaitStatus("a") { it == ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0f, PauseReason.HEAT) }
        assertThat(log).isEmpty()
        gate.value = null
        withTimeout(20_000) { process.join() }
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
    }

    @Test
    fun `조각이 늦게 몰려 와도 푸는 사이마다 쉬고 진행률이 나아가며, 멈추면 저장한 자리로 돌아간다`() = runBlocking<Unit> {
        enqueue("기준")
        processor().drain()
        enqueue("a")
        transcriber.held = 4
        transcriber.made = 0
        transcriber.onChunk = { if (it == 1) gate.value = PauseReason.HEAT }
        val process = launch(Dispatchers.Default) { processor().drain() }
        awaitStatus("a") { it == ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0.4f, PauseReason.HEAT) }
        assertThat(transcriber.made).isEqualTo(2)
        assertThat(processing.words("a")).isEmpty()

        processing.cancel("a", now = 1)
        withTimeout(20_000) { process.join() }
        assertThat(status("a")).isEqualTo(ProcessingStatus.Cancelled(RunStage.TRANSCRIBE, 0f))
        gate.value = null
        transcriber.onChunk = {}
        processing.resume("a", now = 2)
        processor().drain()
        assertThat(result("a")).isEqualTo(result("기준"))
    }

    @Test
    fun `어느 조각을 풀고 있든 녹음이 시작되면 엔진을 놓고, 끝난 뒤 이은 결과가 한 번에 끝낸 것과 같다`() = runBlocking<Unit> {
        enqueue("기준")
        processor().drain()
        val expected = result("기준")

        for (stage in RunStage.entries) for (chunk in 0..4) {
            val id = "$stage-$chunk"
            enqueue(id)
            val (engine, name) = if (stage == RunStage.TRANSCRIBE) transcriber to "전사" else diarizer to "분리"
            engine.hangAfter = chunk // 이 조각은 저절로 끝나지 않는다. 끝나기를 기다리면 시험이 멈춘다.
            log.clear()
            val process = launch(Dispatchers.Default) { processor().drain() }
            withTimeout(20_000) { engine.hung.await() }
            gate.value = PauseReason.RECORDING
            awaitStatus(id) { it == ProcessingStatus.Paused(stage, chunk / 5f, PauseReason.RECORDING) }
            assertThat(log.last()).isEqualTo("$name 닫기")

            engine.reset()
            gate.value = null
            withTimeout(20_000) { process.join() }
            assertThat(status(id)).isEqualTo(ProcessingStatus.Done())
            assertThat(log.filter { it.startsWith("$name 열기") })
                .containsExactly("$name 열기 0", "$name 열기 ${chunk * 16_000L}").inOrder()
            assertThat(result(id)).isEqualTo(expected)
        }
    }

    @Test
    fun `조각을 저장하는 앞뒤로 녹음이 시작됐다 끝나기를 되풀이해도 결과가 같다`() = runBlocking<Unit> {
        enqueue("기준")
        processor().drain()
        val expected = result("기준")

        // 조각을 넘기는 바로 그때 녹음이 시작된다. 저장하기 전, 저장하는 도중, 저장한 뒤 어디에서 버려질지는 그때그때 다르다.
        val blink = { _: Int -> launch(Dispatchers.Default) { gate.value = PauseReason.RECORDING; delay(2); gate.value = null }; Unit }
        transcriber.onChunk = blink
        diarizer.onChunk = blink
        repeat(20) { round ->
            enqueue("$round")
            withTimeout(20_000) { launch(Dispatchers.Default) { processor().drain() }.join() }
            assertThat(status("$round")).isEqualTo(ProcessingStatus.Done())
            assertThat(result("$round")).isEqualTo(expected)
        }
    }

    @Test
    fun `식기를 기다리는 동안 녹음이 시작돼도 엔진을 놓는다`() = runBlocking<Unit> {
        enqueue("a")
        transcriber.onChunk = { if (it == 1) gate.value = PauseReason.HEAT }
        val process = launch(Dispatchers.Default) { processor().drain() }
        awaitStatus("a") { it == ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0.4f, PauseReason.HEAT) }
        gate.value = PauseReason.RECORDING
        awaitStatus("a") { it == ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0.4f, PauseReason.RECORDING) }
        withTimeout(20_000) { while ("전사 닫기" !in log) delay(1) }
        gate.value = null
        withTimeout(20_000) { process.join() }
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
        assertThat(log[2]).isEqualTo("전사 열기 32000")
    }

    @Test
    fun `쉬는 중에 끼어든 녹음이 곧바로 끝나도 멈춘 채로 남지 않는다`() = runBlocking<Unit> {
        enqueue("a")
        transcriber.onChunk = { if (it == 1) gate.value = PauseReason.HEAT }
        transcriber.onClose = { gate.value = null } // 엔진을 놓는 사이에 녹음도 끝나고 기기도 식었다
        val process = launch(Dispatchers.Default) { processor().drain() }
        awaitStatus("a") { it == ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0.4f, PauseReason.HEAT) }
        gate.value = PauseReason.RECORDING
        withTimeout(20_000) { process.join() }
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
    }

    @Test
    fun `녹음하는 동안에 시작한 처리는 녹음이 끝날 때까지 소리도 바꾸지 않고 엔진도 열지 않는다`() = runBlocking<Unit> {
        enqueue("a")
        gate.value = PauseReason.RECORDING
        val process = launch(Dispatchers.Default) { processor().drain() }
        awaitStatus("a") { it == ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0f, PauseReason.RECORDING) }
        assertThat(files.speech("a").exists()).isFalse()
        assertThat(log).isEmpty()
        gate.value = null
        withTimeout(20_000) { process.join() }
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
    }

    @Test
    fun `녹음에 여러 번 비켜 준 것을 앱이 죽은 것으로 세지 않는다`() = runBlocking<Unit> {
        enqueue("a")
        transcriber.hangAfter = 0
        val process = launch(Dispatchers.Default) { processor().drain() }
        repeat(5) {
            withTimeout(20_000) { transcriber.hung.await() }
            gate.value = PauseReason.RECORDING
            awaitStatus("a") { it is ProcessingStatus.Paused }
            transcriber.reset()
            transcriber.hangAfter = 0
            gate.value = null
        }
        withTimeout(20_000) { transcriber.hung.await() }
        process.cancelAndJoin() // 다시 풀다가 앱이 죽었다
        transcriber.reset()
        processing.requeueLeftBehind(now = 1)
        assertThat(status("a")).isInstanceOf(ProcessingStatus.Queued::class.java)
        processor().drain()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
    }

    @Test
    fun `녹음에 비켜 준 동안 멈추기를 누르면 녹음이 끝나도 잇지 않는다`() = runBlocking<Unit> {
        enqueue("a")
        transcriber.hangAfter = 2
        val process = launch(Dispatchers.Default) { processor().drain() }
        withTimeout(20_000) { transcriber.hung.await() }
        gate.value = PauseReason.RECORDING
        awaitStatus("a") { it is ProcessingStatus.Paused }
        processing.cancel("a", now = 1)
        withTimeout(20_000) { process.join() }
        gate.value = null
        assertThat(status("a")).isEqualTo(ProcessingStatus.Cancelled(RunStage.TRANSCRIBE, 0.4f))
        assertThat(log).containsExactly("전사 열기 0", "전사 닫기").inOrder()
    }

    @Test
    fun `배터리가 모자라면 기다리지 않고 물러나고, 충전하면 저장한 자리부터 잇는다`() = runBlocking<Unit> {
        enqueue("a")
        val settled = CopyOnWriteArrayList<Settled>()
        transcriber.onChunk = { if (it == 1) gate.value = PauseReason.CHARGER }
        processor().drain { _, how -> settled += how }
        assertThat(status("a")).isEqualTo(ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0.4f, PauseReason.CHARGER))
        assertThat(log).containsExactly("전사 열기 0", "전사 닫기", "충전 기다림").inOrder()
        assertThat(settled).containsExactly(Settled.WAITS_FOR_CHARGER)
        // 앱을 새로 켜거나 다른 녹음의 시간이 다 돼도 충전기를 계속 기다린다.
        processing.requeueLeftBehind(now = 1)
        processing.pauseAll(PauseReason.TIME_LIMIT, now = 1)
        processing.requeueTimeLimited(now = 1)
        assertThat(processing.next()).isNull()

        gate.value = null
        transcriber.onChunk = {}
        processing.resume(checkNotNull(processing.nextHeld(PauseReason.CHARGER)), now = 2)
        processor().drain { _, how -> settled += how }
        assertThat(log[3]).isEqualTo("전사 열기 32000")
        assertThat(settled).containsExactly(Settled.WAITS_FOR_CHARGER, Settled.DONE).inOrder()
        assertThat(processing.nextHeld(PauseReason.CHARGER)).isNull()
    }

    @Test
    fun `화자를 나누지 않기로 하면 전사만 하고 모든 말의 화자가 모름이다`() = runBlocking<Unit> {
        enqueue("a", TranscriptOptions(hasSpeakers = false))
        processor().drain()
        assertThat(log).containsExactly("전사 열기 0", "전사 닫기").inOrder()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
        val transcript = transcripts.observe("a").first()
        assertThat(transcript.lines.joinToString(" ") { it.text }).isEqualTo("w0 w1 w2 w3 w4")
        assertThat(transcript.lines.map { it.speaker }.distinct()).containsExactly(LineSpeaker.Unknown)
        assertThat(transcript.speakers).isEmpty()
    }

    @Test
    fun `화자 모델이 없으면 글은 남기고 끝내며, 모델이 생기면 화자만 나눈다`() = runBlocking<Unit> {
        enqueue("기준")
        processor().drain()
        val expected = transcripts.observe("기준").first().lines.map { it.text to (it.speaker as LineSpeaker.Known).speaker.number }

        val installed = voices.value
        voices.value = null
        enqueue("a")
        log.clear()
        val settled = CopyOnWriteArrayList<Settled>()
        processor().drain { _, how -> settled += how }
        assertThat(log).containsExactly("전사 열기 0", "전사 닫기").inOrder()
        assertThat(settled).containsExactly(Settled.DONE_WITHOUT_SPEAKERS)
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done(isMissingSpeakers = true))
        val plain = transcripts.observe("a").first()
        assertThat(plain.lines.joinToString(" ") { it.text }).isEqualTo("w0 w1 w2 w3 w4")
        assertThat(plain.lines.map { it.speaker }.distinct()).containsExactly(LineSpeaker.Unknown)
        assertThat(files.speech("a").exists()).isFalse()

        // 전사는 다시 하지 않는다.
        voices.value = installed
        processing.requeueDiarization("a", now = 1)
        processor().drain { _, how -> settled += how }
        assertThat(log.drop(2)).containsExactly("분리 열기 0", "분리 닫기").inOrder()
        assertThat(settled.last()).isEqualTo(Settled.DONE)
        val lines = transcripts.observe("a").first().lines
        assertThat(lines.map { it.text to (it.speaker as LineSpeaker.Known).speaker.number }).isEqualTo(expected)
    }

    @Test
    fun `화자 모델이 없어 글만 정리하는 일도 녹음하는 동안에는 하지 않는다`() = runBlocking<Unit> {
        voices.value = null
        enqueue("a")
        processor().drain()
        processing.requeueDiarization("a", now = 1)
        gate.value = PauseReason.RECORDING
        val process = launch(Dispatchers.Default) { processor().drain() }
        delay(300)
        assertThat(status("a")).isNotInstanceOf(ProcessingStatus.Done::class.java)
        gate.value = null
        withTimeout(20_000) { process.join() }
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done(isMissingSpeakers = true))
    }

    @Test
    fun `화자를 나누는 도중에 모델이 없어져도 글은 남고, 다시 나누면 저장한 자리부터 간다`() = runBlocking<Unit> {
        enqueue("a")
        diarizer.failOnceWith = EngineException(EngineFailure.ENGINE_DIED, "시험")
        processor().drain()
        val installed = voices.value
        voices.value = null
        processing.resume("a", now = 1)
        processor().drain()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done(isMissingSpeakers = true))
        voices.value = installed
        log.clear()
        processing.requeueDiarization("a", now = 2)
        processor().drain()
        assertThat(log).containsExactly("분리 열기 16000", "분리 닫기").inOrder()
        assertThat(processing.activity(diarizeRun("a")).toList()).hasSize(5)
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
    }

    @Test
    fun `화자만 나누다 멈추면 글만 있는 상태로 돌아가고, 다시 나누면 저장한 자리부터 간다`() = runBlocking<Unit> {
        val installed = voices.value
        voices.value = null
        enqueue("a")
        processor().drain()
        val plain = transcripts.observe("a").first()
        voices.value = installed
        log.clear()
        processing.requeueDiarization("a", now = 1)
        diarizer.hangAfter = 2
        val settled = CopyOnWriteArrayList<Settled>()
        val process = launch(Dispatchers.Default) { processor().drain { _, how -> settled += how } }
        withTimeout(20_000) { diarizer.hung.await() }
        processing.cancel("a", now = 2)
        withTimeout(20_000) { process.join() }
        assertThat(log).containsExactly("분리 열기 0", "분리 닫기").inOrder()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done(isMissingSpeakers = true))
        assertThat(transcripts.observe("a").first()).isEqualTo(plain)
        assertThat(settled).isEmpty() // 스스로 멈춘 것은 알리지 않는다.

        diarizer.reset()
        processing.requeueDiarization("a", now = 3)
        processor().drain()
        assertThat(log[2]).isEqualTo("분리 열기 32000")
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
        assertThat(transcripts.observe("a").first().speakers).hasSize(2)
    }

    @Test
    fun `마지막 조각을 저장한 직후 엔진이 죽어도 실제로 돈 장치를 안다`() = runBlocking<Unit> {
        enqueue("a")
        for (engine in listOf(transcriber, diarizer)) {
            engine.onChunk = { second -> if (second == 4) engine.failOnceWith = EngineException(EngineFailure.ENGINE_DIED, "시험") }
            processor().drain()
            assertThat(status("a")).isInstanceOf(ProcessingStatus.Failed::class.java)
            engine.onChunk = {}
            processing.resume("a", now = 1)
        }
        processor().drain()
        assertThat(log.filter { "열기" in it }).containsExactly("전사 열기 0", "전사 열기 80000", "분리 열기 0", "분리 열기 80000").inOrder()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
        for (id in listOf(1L, diarizeRun("a"))) {
            assertThat(processing.observeRun(id).first()!!.usedDevice).isEqualTo(ComputeDevice.CPU)
        }
    }

    @Test
    fun `저장공간이 꽉 차 조각을 적지 못했으면 그렇다고 한다`() = runBlocking<Unit> {
        enqueue("a")
        transcriber.onChunk = { second -> if (second == 2) throw SQLException("Error code: 13, message: database or disk is full") }
        processor().drain()
        assertThat((status("a") as ProcessingStatus.Failed).failure).isEqualTo(EngineFailure.STORAGE_FULL)
    }

    @Test
    fun `저장공간이 꽉 차 실패했다고 적지도 못하면 물러났다가, 다음에 저장한 자리부터 잇는다`() = runBlocking<Unit> {
        enqueue("a")
        val processor = processor()
        transcriber.onChunk = { second ->
            if (second == 2) {
                runBlocking { fillDisk() }
                throw SQLException("Error code: 13, message: database or disk is full")
            }
        }
        withTimeout(20_000) { processor.drain { _, how -> error("끝나지 않았다: $how") } }
        assertThat(log).containsExactly("전사 열기 0", "전사 닫기").inOrder()
        assertThat(files.speech("a").exists()).isFalse() // 물러나면서도 다시 만들 수 있는 것은 비웠다.

        // 아직 자리가 없다. 다시 시켜도 되풀이하지 않는다.
        withTimeout(20_000) { processor.drain() }
        assertThat(log).hasSize(2)

        transcriber.onChunk = {}
        freeDisk()
        processor.drain()
        assertThat(log.filter { "열기" in it }).containsExactly("전사 열기 0", "전사 열기 32000", "분리 열기 0").inOrder()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
    }

    @Test
    fun `처리기가 도중에 멈춰도 앱이 살아 있는 채로 다음 처리기가 저장한 자리부터 잇는다`() = runBlocking<Unit> {
        enqueue("a")
        val processor = processor()
        transcriber.hangAfter = 2
        val job = launch(Dispatchers.Default) { processor.drain() }
        transcriber.hung.await()
        job.cancelAndJoin()
        assertThat(status("a")).isInstanceOf(ProcessingStatus.Running::class.java)

        transcriber.reset()
        processor.drain()
        assertThat(log.filter { "열기" in it }).containsExactly("전사 열기 0", "전사 열기 32000", "분리 열기 0").inOrder()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
    }

    /** 처리 상태를 더 적을 수 없게 한다. */
    private suspend fun fillDisk() = run("CREATE TRIGGER full BEFORE UPDATE ON processing_runs BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END")

    private suspend fun freeDisk() = run("DROP TRIGGER full")

    private suspend fun run(sql: String) = database.useWriterConnection { connection -> connection.usePrepared(sql) { it.step() } }

    @Test
    fun `끝까지 간 단계마다 잰 값을 남긴다`() = runBlocking<Unit> {
        enqueue("a")
        assertThat(diagnostics.observe(RunStage.TRANSCRIBE).first()).isNull()
        processor().drain()
        val measured = diagnostics.observe(RunStage.TRANSCRIBE).first()!!
        assertThat(measured.modelSha256).isEqualTo("aaa")
        assertThat(measured.device).isEqualTo(ComputeDevice.CPU)
        assertThat(measured.openMillis).isEqualTo(10)
        assertThat(measured.computeMillis).isEqualTo(100) // 조각 다섯과 걸음 다섯. 저장하고 쉰 시간은 세지 않는다.
        assertThat(measured.audioMillis).isEqualTo(5_000)
        assertThat(measured.realTimeFactor).isEqualTo(0.02)
        assertThat(measured.peakMemoryBytes).isEqualTo(5_000)
        assertThat(diagnostics.observe(RunStage.DIARIZE).first()!!.modelId).isEqualTo("diar")

        // 마지막 조각을 저장한 뒤에 멈췄다 이으면 새로 처리할 것이 없다. 그 0초짜리로 덮지 않는다.
        enqueue("b")
        transcriber.onChunk = { if (it == 4) gate.value = PauseReason.CHARGER }
        processor().drain()
        gate.value = null
        transcriber.onChunk = {}
        processing.resume("b", now = 1)
        processor().drain()
        assertThat(status("b")).isEqualTo(ProcessingStatus.Done())
        assertThat(diagnostics.observe(RunStage.TRANSCRIBE).first()).isEqualTo(measured)
    }

    @Test
    fun `엔진이 실패해도 까닭을 남기고 다음 녹음으로 간다`() = runBlocking<Unit> {
        enqueue("a")
        enqueue("b")
        transcriber.failOnceWith = EngineException(EngineFailure.OUT_OF_MEMORY, "종료 까닭 3")
        processor().drain()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Failed(RunStage.TRANSCRIBE, 0.2f, EngineFailure.OUT_OF_MEMORY))
        assertThat(processing.observeRun(1).first()!!.errorDetail).isEqualTo("종료 까닭 3")
        assertThat(status("b")).isEqualTo(ProcessingStatus.Done())
        // 이미 받아 적은 앞부분은 남는다.
        assertThat(transcripts.observe("a").first().lines.map { it.text }).containsExactly("w0")
        assertThat(log.filter { "못 엶" in it }).isEmpty()

        // 모델 탓일 때만 모델을 다시 확인하게 한다.
        diarizer.failOnceWith = EngineException(EngineFailure.MODEL_UNUSABLE, "시험")
        processing.resume("a", now = 1)
        processor().drain()
        assertThat(log.filter { "못 엶" in it }).containsExactly("못 엶 diar")
    }

    @Test
    fun `모델이 없으면 없다고 하고, 모델이 바뀌면 섞지 않고 처음부터 한다`() = runBlocking<Unit> {
        enqueue("a")
        val installed = speech.value
        speech.value = null
        processor().drain()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Failed(RunStage.TRANSCRIBE, 0f, EngineFailure.MODEL_MISSING))

        speech.value = installed
        transcriber.failOnceWith = EngineException(EngineFailure.ENGINE_DIED, "시험")
        processing.resume("a", now = 1)
        processor().drain()
        speech.value = installed!!.copy(sha256 = "다른 파일")
        processing.resume("a", now = 2)
        processor().drain()
        assertThat(log.filter { it.startsWith("전사 열기") }).containsExactly("전사 열기 0", "전사 열기 0")
        assertThat(transcripts.observe("a").first().lines.joinToString(" ") { it.text }).isEqualTo("w0 w1 w2 w3 w4")
    }

    @Test
    fun `장치를 바꾸면 하던 전사도 저장한 자리부터 새 장치로 잇는다`() = runBlocking<Unit> {
        enqueue("a")
        transcriber.failOnceWith = EngineException(EngineFailure.ENGINE_DIED, "시험")
        processor().drain()
        settings.setTranscriptionDevice(ComputeDevice.GPU)
        processing.resume("a", now = 1)
        processor().drain()
        assertThat(transcriber.devices).containsExactly(ComputeDevice.CPU, ComputeDevice.GPU).inOrder()
        assertThat(log.filter { it.startsWith("전사 열기") }).containsExactly("전사 열기 0", "전사 열기 16000").inOrder()
        assertThat(transcripts.observe("a").first().lines.joinToString(" ") { it.text }).isEqualTo("w0 w1 w2 w3 w4")

        // 골라 둔 장치를 이제 쓸 수 없으면 기본값으로 돌아간다.
        assertThat(ProcessingSettings(saved).transcriptionDevice.first()).isEqualTo(DEFAULT_TRANSCRIPTION_DEVICE)
    }

    // ---- NPU ----

    private suspend fun transcription(id: String) = processing.observeRun(diarizeRun(id) - 1).first()!!

    private suspend fun madeWith(id: String) = processing.observeMadeWith(id).first().first { it.stage == RunStage.TRANSCRIBE }

    /** 구간을 이으면 빈틈도 겹침도 없다. 가짜 엔진의 말은 자리마다 달라, 글이 같으면 자리도 같다. */
    private suspend fun assertWhole(id: String, seconds: Int) {
        assertThat(status(id)).isEqualTo(ProcessingStatus.Done())
        assertThat(transcripts.observe(id).first().lines.joinToString(" ") { it.text }).isEqualTo((0 until seconds).joinToString(" ") { "w$it" })
        assertThat(madeWith(id).millisByDevice.values.sum()).isEqualTo(seconds * 1000L)
    }

    @Test
    fun `NPU 가 도중에 실패하면 끝난 조각은 두고 그 자리부터 CPU 로 이으며, 실제로 돈 장치를 적는다`() = runBlocking<Unit> {
        npu.value = NPU_MODEL
        transcriber.npuFailsAt = 12
        enqueue("a", seconds = 20)
        processor().drain()
        assertWhole("a", 20)
        assertThat(log.filter { it.startsWith("전사 열기") }).containsExactly("전사 열기 0", "전사 열기 192000").inOrder()
        assertThat(madeWith("a").millisByDevice).containsExactly(ComputeDevice.NPU, 12_000L, ComputeDevice.CPU, 8_000L)
        assertThat(madeWith("a").npuModel!!.sha256).isEqualTo("ccc")
        assertThat(transcription("a").usedDevice).isEqualTo(ComputeDevice.MIXED)
        assertThat(transcription("a").acceleratorShare).isNull() // NPU 는 연산량을 알려 주지 않는다. 지어내지 않는다.
        assertThat(transcription("a").npuFailures).isEqualTo(1)

        val measured = diagnostics.observe(RunStage.TRANSCRIBE).first()!!
        assertThat(measured.device).isEqualTo(ComputeDevice.MIXED)
        assertThat(measured.audioMillisByDevice).containsExactly(ComputeDevice.NPU, 12_000L, ComputeDevice.CPU, 8_000L)
        assertThat(measured.npuFailure).isEqualTo("NPU_FAILED: 시험")
        assertThat(measured.npuModel!!.sha256).isEqualTo("ccc")
        // 두 번 연 시간을 더하고, 실패하기까지의 시간은 계산한 시간에 든다(부를 때마다 10ms 가는 시계).
        assertThat(measured.openMillis).isEqualTo(20)
        assertThat(measured.computeMillis).isEqualTo(410)
    }

    @Test
    fun `NPU 로 열지 못했으면 NPU 로 했다고 어디에도 적지 않는다`() = runBlocking<Unit> {
        npu.value = NPU_MODEL
        transcriber.npuFailsAt = 0
        enqueue("a", seconds = 20)
        processor().drain()
        assertWhole("a", 20)
        assertThat(madeWith("a").millisByDevice).containsExactly(ComputeDevice.CPU, 20_000L)
        assertThat(madeWith("a").npuModel).isNull()
        assertThat(transcription("a").usedDevice).isEqualTo(ComputeDevice.CPU)
        assertThat(diagnostics.observe(RunStage.TRANSCRIBE).first()!!.device).isEqualTo(ComputeDevice.CPU)
        assertThat(log).contains("못 엶 npu")
    }

    @Test
    fun `NPU 가 이어서 두 번 실패한 녹음은 끝까지 CPU 로 하고, 다음 녹음은 다시 NPU 로 해 본다`() = runBlocking<Unit> {
        npu.value = NPU_MODEL
        transcriber.npuFailsAt = 0
        enqueue("a", seconds = 40)
        // 앞의 두 번은 CPU 로 이어 조금 하다가 앱이 죽는다.
        for (chunk in listOf(5, 10, null)) {
            transcriber.reset()
            chunk?.let { transcriber.hangAfter = it }
            val process = launch(Dispatchers.Default) { processor().drain() }
            if (chunk != null) {
                withTimeout(20_000) { transcriber.hung.await() }
                process.cancelAndJoin()
                processing.requeueLeftBehind(now = 1)
            } else {
                withTimeout(20_000) { process.join() }
            }
        }
        assertThat(transcriber.devices).containsExactly(
            ComputeDevice.NPU, ComputeDevice.CPU, ComputeDevice.NPU, ComputeDevice.CPU, ComputeDevice.CPU,
        ).inOrder()
        assertWhole("a", 40)

        enqueue("b", seconds = 20)
        processor().drain()
        assertThat(transcriber.devices.takeLast(2)).containsExactly(ComputeDevice.NPU, ComputeDevice.CPU).inOrder()
    }

    @Test
    fun `NPU 가 조각을 만들었으면 실패한 횟수를 다시 센다`() = runBlocking<Unit> {
        npu.value = NPU_MODEL
        enqueue("a", seconds = 60)
        // 저마다 NPU 로 조금 하다 실패하고, CPU 로 잇다가 앱이 죽는다.
        for ((failsAt, diesAt) in listOf(3 to 6, 9 to 12, 15 to 18)) {
            transcriber.reset()
            transcriber.npuFailsAt = failsAt
            transcriber.hangAfter = diesAt
            val process = launch(Dispatchers.Default) { processor().drain() }
            withTimeout(20_000) { transcriber.hung.await() }
            process.cancelAndJoin()
            processing.requeueLeftBehind(now = 1)
            assertThat(transcription("a").npuFailures).isEqualTo(1)
        }
        transcriber.reset()
        transcriber.npuFailsAt = null
        processor().drain()
        assertThat(transcriber.devices.last()).isEqualTo(ComputeDevice.NPU)
        assertWhole("a", 60)
        assertThat(madeWith("a").millisByDevice).containsExactly(ComputeDevice.NPU, 51_000L, ComputeDevice.CPU, 9_000L)
    }

    @Test
    fun `어느 조각에서 끊겨도 다른 장치로 이은 글이 한 번에 한 것과 같다`() = runBlocking<Unit> {
        enqueue("기준", seconds = 40)
        processor().drain()
        val expected = result("기준")
        for (first in listOf(null, NPU_MODEL)) for (chunk in listOf(0, 1, 7, 8, 9, 20)) {
            val id = "$first-$chunk"
            enqueue(id, seconds = 40)
            npu.value = first
            transcriber.hangAfter = chunk
            val process = launch(Dispatchers.Default) { processor().drain() }
            withTimeout(20_000) { transcriber.hung.await() }
            // 녹음이 시작돼 엔진을 놓고, 그 사이에 NPU 모델을 설치하거나 지웠다.
            gate.value = PauseReason.RECORDING
            awaitStatus(id) { it is ProcessingStatus.Paused }
            npu.value = if (first == null) NPU_MODEL else null
            transcriber.reset()
            gate.value = null
            withTimeout(20_000) { process.join() }
            val (before, after) = if (first == null) ComputeDevice.CPU to ComputeDevice.NPU else ComputeDevice.NPU to ComputeDevice.CPU
            assertThat(transcriber.devices.takeLast(2)).containsExactly(before, after).inOrder()
            assertThat(madeWith(id).millisByDevice.filterValues { it > 0 }).isEqualTo(
                mapOf(before to chunk * 1000L, after to (40 - chunk) * 1000L).filterValues { it > 0 },
            )
            assertThat(result(id)).isEqualTo(expected)
        }
    }

    @Test
    fun `엔진 설정이 달라졌거나 상태를 거절하면 그 단계만 처음부터 한다`() = runBlocking<Unit> {
        for (change in listOf<() -> Unit>({ diarizer.settings = "바뀐 설정" }, { diarizer.rejectsState = true })) {
            val id = "녹음 ${log.size}"
            enqueue(id)
            diarizer.failOnceWith = EngineException(EngineFailure.ENGINE_DIED, "시험")
            processor().drain()
            log.clear()
            change()
            processing.resume(id, now = 1)
            processor().drain()
            assertThat(log.filter { "열기" in it }).containsExactly("분리 열기 16000", "분리 열기 0").inOrder()
            assertThat(status(id)).isEqualTo(ProcessingStatus.Done())
            assertThat(processing.activity(diarizeRun(id)).toList().map { it.firstFrame }).containsExactly(0L, 100L, 200L, 300L, 400L).inOrder()
        }
    }

    private suspend fun register(word: String, vararg readings: String) = dictionary.save(Term(0, word, readings.toList(), null))

    @Test
    fun `도중에 단어장을 고쳐도 시작할 때의 단어로 끝까지 가고, 다음 전사부터 새 단어를 쓴다`() = runBlocking<Unit> {
        register("Figma", "피그마")
        enqueue("a")
        transcriber.hangAfter = 2
        val process = launch(Dispatchers.Default) { processor().drain() }
        withTimeout(20_000) { transcriber.hung.await() }
        register("Jira")
        process.cancelAndJoin()
        transcriber.reset()
        processing.requeueLeftBehind(now = 1)
        processor().drain()
        val figma = ListedWord("Figma", listOf("피그마"))
        assertThat(transcriber.words).containsExactly(listOf(figma), listOf(figma)).inOrder()
        assertThat(log.filter { it.startsWith("전사 열기") }).containsExactly("전사 열기 0", "전사 열기 32000").inOrder()
        assertThat(processing.savedWords(1)).isEmpty() // 다 쓴 단어장은 남기지 않는다.

        // 시작하기 전에 멈춰 둔 것은 아직 시작한 것이 아니다.
        gate.value = PauseReason.CHARGER
        enqueue("b")
        processor().drain()
        register("Slack")
        gate.value = null
        processing.resume("b", now = 2)
        processor().drain()
        assertThat(transcriber.words.last().map { it.text }).containsExactly("Figma", "Jira", "Slack")
    }

    @Test
    fun `이미 전사한 녹음을 다시 전사하면 그때의 단어장을 그 폴더의 단어까지 엔진에 준다`() = runBlocking<Unit> {
        register("윤아 그룹장")
        enqueue("a")
        processor().drain()
        val (work, home) = listOf("회사", "집").map { recordings.createFolder(it, now = 0) }
        recordings.moveToFolder("a", work)
        register("윤아 그룹장", "유남국장")
        dictionary.save(Term(0, "QRMT", listOf("QRMS"), work))
        dictionary.save(Term(0, "Figma", emptyList(), home))
        processing.enqueue("a", TranscriptOptions(), now = 1)
        processor().drain()
        assertThat(transcriber.words.map { it.toSet() }).containsExactly(
            setOf(ListedWord("윤아 그룹장", emptyList())),
            setOf(ListedWord("윤아 그룹장", listOf("유남국장")), ListedWord("QRMT", listOf("QRMS"))),
        ).inOrder()
    }

    @Test
    fun `빠진 말을 다시 듣기로 한 전사는 어디서 끊겨도 끝까지 다시 듣고, 되찾은 단어를 그대로 적는다`() = runBlocking<Unit> {
        enqueue("한 번에", TranscriptOptions(rehearsMissed = true))
        processor().drain()
        val expected = processing.words("한 번에")
        assertThat(expected.map { it.isRecovered }).containsExactly(false, true, false, false, true).inOrder()
        for (made in 1..4) {
            val id = "끊김 $made"
            enqueue(id, TranscriptOptions(rehearsMissed = true))
            transcriber.hangAfter = made
            val process = launch(Dispatchers.Default) { processor().drain() }
            withTimeout(20_000) { transcriber.hung.await() }
            process.cancelAndJoin()
            transcriber.reset()
            log.clear()
            processing.requeueLeftBehind(now = 1)
            processor().drain()
            assertThat(log.filter { it.startsWith("전사 열기") }).containsExactly("전사 열기 ${made * 16_000}")
            assertThat(processing.words(id)).isEqualTo(expected)
        }
        enqueue("끔")
        processor().drain()
        assertThat(processing.words("끔").none { it.isRecovered }).isTrue()
    }

    @Test
    fun `이어서 할 때 단어의 지문이 다르면 지금 단어장으로 처음부터 한다`() = runBlocking<Unit> {
        register("Figma")
        enqueue("a")
        transcriber.failOnceWith = EngineException(EngineFailure.ENGINE_DIED, "시험")
        processor().drain()
        register("Jira")
        transcriber.rules = 2 // 앱을 올려 엔진이 단어를 고르는 규칙이 바뀌었다.
        processing.resume("a", now = 1)
        processor().drain()
        assertThat(log.filter { it.startsWith("전사 열기") }).containsExactly("전사 열기 0", "전사 열기 16000", "전사 열기 0").inOrder()
        assertThat(transcriber.words.map { words -> words.map { it.text } })
            .containsExactly(listOf("Figma"), listOf("Figma"), listOf("Figma", "Jira")).inOrder()
        assertThat(transcripts.observe("a").first().lines.joinToString(" ") { it.text }).isEqualTo("w0 w1 w2 w3 w4")
    }

    @Test
    fun `단어를 쓰지 않기로 했거나 단어가 없으면 엔진에 아무것도 주지 않는다`() = runBlocking<Unit> {
        enqueue("없음")
        processor().drain()
        val plain = processing.observeRun(1).first()!!.engine!!.settings
        register("Figma")
        enqueue("끔", TranscriptOptions(usesWords = false))
        processor().drain()
        enqueue("켬")
        processor().drain()
        assertThat(transcriber.words.map { it.size }).containsExactly(0, 0, 1).inOrder()
        assertThat(processing.observeRun(3).first()!!.engine!!.settings).isEqualTo(plain)
        assertThat(processing.observeRun(5).first()!!.engine!!.settings).isNotEqualTo(plain)
        assertThat(result("끔")).isEqualTo(result("없음"))
    }

    @Test
    fun `처리하는 도중에 녹음을 지워도 조용히 멈춘다`() = runBlocking<Unit> {
        enqueue("a")
        transcriber.hangAfter = 1
        val process = launch(Dispatchers.Default) { processor().drain() }
        withTimeout(20_000) { transcriber.hung.await() }
        recordings.delete("a")
        withTimeout(20_000) { process.join() }
        assertThat(status("a")).isEqualTo(ProcessingStatus.None)
        assertThat(files.directory("a").exists()).isFalse()
    }

    @Test
    fun `처리하는 도중에 휴지통에 넣으면 멈추고, 되살려 이으면 저장한 자리부터 간다`() = runBlocking<Unit> {
        val trash = Trash(database, recordings, files, { ClockReading(boot = 1, elapsedMillis = 0, networkMillis = null) }, {}, Dispatchers.IO)
        enqueue("a")
        transcriber.hangAfter = 2
        val process = launch(Dispatchers.Default) { processor().drain() }
        withTimeout(20_000) { transcriber.hung.await() }
        trash.put("a")
        withTimeout(20_000) { process.join() }
        processing.resume("a", now = 1)
        processor().drain()
        assertThat(log).containsExactly("전사 열기 0", "전사 닫기").inOrder()

        transcriber.reset()
        trash.restore("a")
        processing.resume("a", now = 2)
        processor().drain()
        assertThat(log[2]).isEqualTo("전사 열기 32000")
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
    }
}
