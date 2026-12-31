package app.malgyeol.core.processing

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.wav.WavWriter
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.DictionaryRepository
import app.malgyeol.core.database.MalgyeolDatabase
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.TranscriptRepository
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.database.model.RunState
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.processing.measure.EngineDiagnostics
import app.malgyeol.core.processing.measure.EngineMeter
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 녹음하는 동안 미리 하고 끝난 뒤 이은 것이 한꺼번에 한 것과 같은가.
 *
 * 엔진만 가짜다. 결과에 그 자리의 소리가 묻어나므로([FakeEngine.isListening]) 소리를 한 표본이라도 다르게 만들어 주면 드러난다.
 * 진짜 엔진이 조각을 똑같이 내는지는 bench/asr/growing.py 가 본다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HeadStartTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout.seconds(120)
    private lateinit var database: MalgyeolDatabase
    private lateinit var files: RecordingFiles
    private val recordings by lazy { RecordingRepository(database, ProcessSession("시험"), files, Dispatchers.IO) }
    private val processing by lazy { ProcessingRepository(database) }
    private val transcripts by lazy { TranscriptRepository(database) }
    private val dictionary by lazy { DictionaryRepository(database, recordings, { it.length > 1 }) }
    private val log = CopyOnWriteArrayList<String>()
    private val transcriber = FakeTranscriber(log).apply { isListening = true }
    private val diarizer = FakeDiarizer(log).apply { isListening = true }
    private val maker = SpeechAudioMaker { Long.MAX_VALUE }
    private val settings by lazy { ProcessingSettings(folder.settingsFile("s")) }
    private val recordingGate = MutableStateFlow<PauseReason?>(null)
    private val isOpen = MutableStateFlow(true)
    private val voices = MutableStateFlow<VerifiedModel?>(VerifiedModel(File("diar.gguf"), "diar", "r1", "bf16", "bbb"))
    private val speech = MutableStateFlow(VerifiedModel(File("asr.gguf"), "asr", "r1", "q8_0", "aaa"))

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
            ModelRole.NPU_ENCODER -> MutableStateFlow(NPU_MODEL)
            ModelRole.DIARIZATION -> voices
        }
        override suspend fun find(role: ModelRole) = observe(role).first()
        override fun reportUnusable(role: ModelRole, model: VerifiedModel) = Unit
    }

    private val diagnostics by lazy { EngineDiagnostics(folder.settingsFile("d")) }

    /** 앱 프로세스 하나. 새로 만들면 앱을 새로 켠 것과 같다. */
    private inner class App {
        private val turn = EngineTurn()
        private val leftBehind = LeftBehind(processing, files, maker, Dispatchers.IO)
        private val picker = Transcriber(transcriber, models, settings)
        private val stages = StageRunner(
            processing, dictionary, picker, diarizer,
            EngineMeter(FakeProbe { transcriber.isOpen || diarizer.isOpen }), diagnostics,
        )
        private val gate = object : ProcessingGate {
            override val blockedBy: Flow<PauseReason?> = recordingGate
        }
        val processor = RecordingProcessor(
            processing, models, stages, FakeAttributor, maker, files, leftBehind,
            gate, RestStop(processing, gate),
            object : ChargerWait {
                override fun schedule() = Unit
            },
            turn, Dispatchers.IO,
        )

        /** @param onWait 소리가 모자라 기다릴 때마다 불린다. */
        fun headStart(onWait: suspend () -> Unit) = HeadStart(
            processing, dictionary, models, settings, picker, stages, maker, files, leftBehind,
            object : HeadStartGate {
                override val isOpen: Flow<Boolean> = this@HeadStartTest.isOpen
                override suspend fun awaitOpen() { isOpen.first { it } }
            },
            turn, Dispatchers.IO, wait = { onWait() },
        )
    }

    /** 자라는 녹음. 같은 [seed] 면 늘 같은 소리다. */
    private inner class Tape(val id: String, private val format: PcmFormat, seconds: Double, seed: Int) {
        private val sound = Random(seed).nextBytes((seconds * format.sampleRateHz).toInt() * format.frameBytes)
        private val writer: WavWriter
        private var written = 0

        init {
            files.directory(id).mkdirs()
            writer = WavWriter.create(files.audio(id), format)
        }

        val isOver: Boolean get() = written == sound.size

        suspend fun begin() = recordings.begin(NewRecording(id, id, 0, null, format.sampleRateHz, 1))

        /** 끝까지 갔으면 그만 쓴다. */
        @Synchronized
        fun grow(seconds: Double) = write(minOf((seconds * format.sampleRateHz).toInt() * format.frameBytes, sound.size - written))

        private fun write(bytes: Int) {
            writer.append(sound.copyOfRange(written, written + bytes), bytes)
            written += bytes
        }

        /** 녹음을 끝내고 미리 한 것이 있으면 잇기로 한다. 이을지 정하는 규칙은 ProcessingTest 가 본다. */
        suspend fun finish() {
            write(sound.size - written)
            writer.finish()
            recordings.finishOrDiscard(id, sound.size / 2L, 1_000, files.audio(id).length())
            processing.resume(id, now = 0)
        }
    }

    /** 견줄 수 있도록 DB 번호를 뺀 결과 전부. */
    private suspend fun result(id: String): List<Any> {
        assertThat(processing.observeStatus(id).first()).isEqualTo(ProcessingStatus.Done())
        val transcript = transcripts.observe(id).first()
        val run = checkNotNull(processing.run(id, RunStage.DIARIZE)).id
        return transcript.lines.map { line -> listOf(line.startMillis, line.endMillis, line.text, line.words, (line.speaker as LineSpeaker.Known).speaker.number) } +
            processing.activity(run).toList().map { listOf(it.firstFrame, it.probabilities.toList()) }
    }

    private suspend fun waitsForRecording(id: String) =
        (processing.observeStatus(id).first() as? ProcessingStatus.Paused)?.reason == PauseReason.HEAD_START

    /** 끝난 뒤에 한꺼번에 한 것. */
    private suspend fun whole(format: PcmFormat, seconds: Double, seed: Int): List<Any> {
        val tape = Tape("기준 $seconds", format, seconds, seed).also { it.begin() }
        tape.finish()
        processing.enqueue(tape.id, settings.defaults.first().toOptions(), now = 0)
        App().processor.drain()
        return result(tape.id)
    }

    /** 소리가 다 올 때까지 미리 한 뒤 녹음을 끝내고 남은 것을 한다. */
    private suspend fun CoroutineScope.record(tape: Tape, step: () -> Double) {
        val app = App()
        recordEarly(tape, app, step)
        app.processor.drain()
    }

    /** 소리가 다 올 때까지 미리 한 뒤 녹음을 끝낸다. */
    private suspend fun CoroutineScope.recordEarly(tape: Tape, app: App, step: () -> Double) {
        tape.begin()
        val isOver = CompletableDeferred<Unit>()
        val follow = launch(Dispatchers.Default) {
            app.headStart {
                if (tape.isOver) isOver.complete(Unit).also { awaitCancellation() }
                tape.grow(step())
            }.follow(tape.id)
        }
        withTimeout(60_000) { isOver.await() }
        follow.cancelAndJoin()
        tape.finish()
    }

    private fun opened(name: String) = log.filter { it.startsWith("$name 열기") }.map { it.substringAfterLast(' ').toLong() / 16_000 }

    @Test
    fun `소리가 어떻게 자라고 어디서 끝나든 미리 하고 이은 결과가 한꺼번에 한 것과 같다`() = runBlocking<Unit> {
        for ((round, seconds) in listOf(300.0, 477.4, 720.0, 721.03).withIndex()) {
            val format = PcmFormat(if (round % 2 == 0) 16_000 else 44_100)
            val expected = whole(format, seconds, round)
            log.clear()
            val random = Random(round)
            // 엔진이 도는 동안에도 녹음은 자란다.
            val tape = Tape("$seconds", format, seconds, round)
            transcriber.onChunk = { if (!tape.isOver && random.nextInt(40) == 0) tape.grow(random.nextDouble(0.01, 3.0)) }
            record(tape) { random.nextDouble(0.01, 90.0) }
            transcriber.onChunk = {}
            assertWithMessage("$seconds 초").that(result("$seconds")).isEqualTo(expected)
            // 239초마다 나아간다. 마지막 1초는 확정되지 않았다. 끝난 뒤에는 남은 것만 했다.
            val early = ((seconds - 0.1).toInt() - 1) / 239
            assertThat(opened("전사")).isEqualTo(List(early + 1) { it * 239L })
            assertThat(opened("분리")).isEqualTo(List(early + 1) { it * 239L })
        }
        assertThat(files.storedIds().flatMap { files.directory(it).list()!!.toList() }.toSet()).containsExactly("audio.wav")
    }

    @Test
    fun `4분이 되기 전에 끝난 녹음은 아무것도 건드리지 않는다`() = runBlocking<Unit> {
        val tape = Tape("a", PcmFormat(16_000), 239.9, seed = 1)
        record(tape) { 10.0 }
        assertThat(log).isEmpty()
        assertThat(processing.observeStatus("a").first()).isEqualTo(ProcessingStatus.None)
    }

    /** 미리 하는 도중 [stage] 의 [chunk] 번째 조각에서 멈춰 세운 뒤 [then] 을 한다. */
    private suspend fun CoroutineScope.hangEarly(tape: Tape, app: App, stage: RunStage, chunk: Int, then: suspend () -> Unit) {
        tape.begin()
        tape.grow(300.0)
        val engine = if (stage == RunStage.TRANSCRIBE) transcriber else diarizer
        engine.hangAfter = chunk
        val follow = launch(Dispatchers.Default) { app.headStart { delay(5) }.follow(tape.id) }
        withTimeout(20_000) { engine.hung.await() }
        then()
        follow.cancelAndJoin()
        engine.reset()
    }

    @Test
    fun `미리 하는 도중 어디서 녹음이 끝나거나 앱이 죽어도 저장한 자리부터 이어 같은 결과가 된다`() = runBlocking<Unit> {
        val format = PcmFormat(16_000)
        val expected = whole(format, 330.5, seed = 7)
        for (stage in RunStage.entries) for (chunk in listOf(0, 1, 239)) for (hasDied in listOf(false, true)) {
            log.clear()
            val tape = Tape("$stage-$chunk-$hasDied", format, 330.5, seed = 7)
            val app = App()
            hangEarly(tape, app, stage, chunk) {}
            assertThat(transcriber.isOpen || diarizer.isOpen).isFalse()
            // 앱이 죽었으면 끝맺지 못한 녹음이라 새 프로세스의 처리기도 건드리지 않는다. 되살린 뒤에 잇는다.
            val next = if (hasDied) App() else app
            if (hasDied) {
                next.processor.drain()
                assertThat(waitsForRecording(tape.id)).isTrue()
            }
            tape.finish()
            next.processor.drain()
            assertWithMessage(tape.id).that(result(tape.id)).isEqualTo(expected)
            assertThat(opened(if (stage == RunStage.TRANSCRIBE) "전사" else "분리")).containsExactly(0L, chunk.toLong()).inOrder()
        }
    }

    @Test
    fun `녹음이 끝나 남은 것을 하려는 참에 미리 하기가 더 저장해도 그 뒤부터 잇는다`() = runBlocking<Unit> {
        val format = PcmFormat(16_000)
        val expected = whole(format, 330.0, seed = 8)
        log.clear()
        val tape = Tape("a", format, 330.0, seed = 8)
        tape.begin()
        tape.grow(300.0)
        val app = App()
        val isHalfway = CompletableDeferred<Unit>()
        val isResumed = CompletableDeferred<Unit>()
        val chunks = AtomicInteger()
        transcriber.onChunk = { if (chunks.incrementAndGet() == 100) { isHalfway.complete(Unit); runBlocking { isResumed.await() } } }
        val follow = launch(Dispatchers.Default) { app.headStart { delay(5) }.follow("a") }
        isHalfway.await()
        tape.finish()
        val drain = launch(Dispatchers.Default) { app.processor.drain() }
        while (processing.run("a", RunStage.TRANSCRIBE)!!.state != RunState.RUNNING) delay(1)
        delay(100) // 엔진의 차례를 기다린다
        isResumed.complete(Unit)
        while (chunks.get() < 150) delay(1)
        follow.cancelAndJoin()
        drain.join()
        assertThat(opened("전사").last()).isAtLeast(149)
        assertThat(result("a")).isEqualTo(expected)
    }

    @Test
    fun `쉬어야 하면 엔진을 곧바로 놓고, 다시 할 수 있으면 저장한 자리부터 잇는다`() = runBlocking<Unit> {
        val format = PcmFormat(16_000)
        val expected = whole(format, 400.0, seed = 3)
        log.clear()
        val tape = Tape("a", format, 400.0, seed = 3)
        val app = App()
        hangEarly(tape, app, RunStage.TRANSCRIBE, 100) {
            isOpen.value = false
            withTimeout(20_000) { while (transcriber.isOpen) delay(1) }
            assertThat(log).containsExactly("전사 열기 0", "전사 닫기").inOrder()
            assertThat(processing.run("a", RunStage.TRANSCRIBE)!!.processedSamples).isEqualTo(100 * 16_000L)
            transcriber.reset()
            tape.grow(100.0)
            isOpen.value = true
            withTimeout(20_000) { while ("분리 닫기" !in log) delay(1) }
        }
        tape.finish()
        app.processor.drain()
        assertThat(result("a")).isEqualTo(expected)
    }

    @Test
    fun `미리 하다 실패하면 그 녹음에서는 더 하지 않고, 실패했다고 적지 않으며, 끝난 뒤에 이어서 끝낸다`() = runBlocking<Unit> {
        val format = PcmFormat(16_000)
        val expected = whole(format, 330.0, seed = 5)
        val engines = listOf<Pair<FakeEngine, String>>(transcriber to "전사", diarizer to "분리")
        for ((round, engine) in engines.withIndex()) {
            log.clear()
            val tape = Tape("$round", format, 330.0, seed = 5)
            tape.begin()
            tape.grow(300.0)
            engine.first.failOnceWith = EngineException(EngineFailure.NPU_FAILED, "시험")
            val app = App()
            withTimeout(20_000) { app.headStart { awaitCancellation() }.follow(tape.id) } // 스스로 그만둔다
            assertThat(opened(engine.second)).containsExactly(0L)
            assertThat(waitsForRecording(tape.id)).isTrue()
            assertThat(processing.run(tape.id, RunStage.TRANSCRIBE)!!.npuFailures).isEqualTo(0)
            tape.finish()
            app.processor.drain()
            assertThat(result(tape.id)).isEqualTo(expected)
        }
    }

    @Test
    fun `NPU 로만 미리 하고, 끝난 뒤에 남은 것이 짧아도 같은 장치로 한다`() = runBlocking<Unit> {
        transcriber.npuFailsAt = 0
        val failing = Tape("a", PcmFormat(16_000), 250.0, seed = 1)
        failing.begin()
        failing.grow(250.0)
        App().headStart { awaitCancellation() }.follow("a")
        assertThat(transcriber.devices).containsExactly(ComputeDevice.NPU)

        transcriber.npuFailsAt = null
        transcriber.devices.clear()
        record(Tape("b", PcmFormat(16_000), 245.0, seed = 1)) { 50.0 }
        assertThat(transcriber.devices).containsExactly(ComputeDevice.NPU, ComputeDevice.NPU)
        assertThat(opened("전사").last()).isEqualTo(239)
    }

    @Test
    fun `녹음하는 동안 단어장이나 고른 것을 바꾸면 처음부터 새것으로 한다`() = runBlocking<Unit> {
        val tape = Tape("a", PcmFormat(16_000), 850.0, seed = 2)
        tape.begin()
        tape.grow(250.0)
        val app = App()
        val steps = ArrayDeque(
            listOf<suspend () -> Unit>(
                { dictionary.save(Term(0, "Figma", emptyList(), null)); tape.grow(300.0) },
                { settings.changeDefaults { copy(language = SpokenLanguage.ENGLISH) }; tape.grow(300.0) },
            ),
        )
        val isOver = CompletableDeferred<Unit>()
        val follow = launch(Dispatchers.Default) {
            app.headStart { (steps.removeFirstOrNull() ?: { isOver.complete(Unit); awaitCancellation() })() }.follow("a")
        }
        withTimeout(60_000) { isOver.await() }
        follow.cancelAndJoin()
        // 한 번, 단어를 바꿔 처음부터 두 번, 말을 바꿔 처음부터 세 번.
        assertThat(opened("전사")).containsExactly(0L, 0L, 239L, 0L, 239L, 478L).inOrder()
        assertThat(transcriber.words.map { words -> words.map { it.text } }.distinct()).containsExactly(emptyList<String>(), listOf("Figma"))
        val run = processing.run("a", RunStage.TRANSCRIBE)!!
        assertThat(run.language).isEqualTo("en")
        assertThat(run.processedSamples).isEqualTo(717 * 16_000L)
    }

    @Test
    fun `빠진 말을 다시 들으며 미리 하고 이은 것도 한꺼번에 한 것과 같다`() = runBlocking<Unit> {
        val format = PcmFormat(16_000)
        settings.changeDefaults { copy(rehearsMissed = true) }
        transcriber.held = 100 // 다시 들을 구간을 다음 묶음에 얹는 엔진은 앞의 조각을 늦게 몰아 넘긴다.
        val expected = whole(format, 550.0, seed = 6)
        record(Tape("a", format, 550.0, seed = 6)) { 60.0 }
        assertThat(result("a")).isEqualTo(expected)
        assertThat(processing.words("a").filter { it.isRecovered }).isNotEmpty()
    }

    @Test
    fun `모델이 바뀌면 섞어 붙이지 않고 그만두며, 끝난 뒤에 처음부터 한다`() = runBlocking<Unit> {
        val format = PcmFormat(16_000)
        val expected = whole(format, 550.0, seed = 4)
        log.clear()
        val tape = Tape("a", format, 550.0, seed = 4)
        tape.begin()
        tape.grow(250.0)
        val app = App()
        withTimeout(20_000) {
            app.headStart { speech.value = speech.value.copy(sha256 = "새것"); tape.grow(300.0) }.follow("a") // 스스로 그만둔다
        }
        assertThat(opened("전사")).containsExactly(0L)
        tape.finish()
        app.processor.drain()
        assertThat(opened("전사")).containsExactly(0L, 0L).inOrder()
        assertThat(result("a")).isEqualTo(expected)
    }

    @Test
    fun `다른 녹음의 처리가 비켜 준 사이에 미리 하고, 끝나면 그것부터 마저 한다`() = runBlocking<Unit> {
        val old = Tape("먼저", PcmFormat(16_000), 5.0, seed = 1).also { it.begin() }
        old.finish()
        processing.enqueue(old.id, TranscriptOptions(), now = 0)
        val app = App()
        transcriber.hangAfter = 2
        val drain = launch(Dispatchers.Default) { app.processor.drain() }
        withTimeout(20_000) { transcriber.hung.await() }
        recordingGate.value = PauseReason.RECORDING
        withTimeout(20_000) { while (transcriber.isOpen) delay(1) }
        transcriber.reset()

        val tape = Tape("지금", PcmFormat(16_000), 330.0, seed = 6)
        recordEarly(tape, app) { 100.0 }
        recordingGate.value = null
        withTimeout(20_000) { drain.join() }
        assertThat(opened("전사")).containsExactly(0L, 0L, 2L, 239L).inOrder()
        assertThat(processing.observeStatus("먼저").first()).isEqualTo(ProcessingStatus.Done())
        assertThat(processing.observeStatus("지금").first()).isEqualTo(ProcessingStatus.Done())
    }

    @Test
    fun `화자 모델이 없으면 글만 미리 한다`() = runBlocking<Unit> {
        voices.value = null
        record(Tape("a", PcmFormat(16_000), 300.0, seed = 1)) { 100.0 }
        assertThat(opened("전사")).containsExactly(0L, 239L).inOrder()
        assertThat(opened("분리")).isEmpty()
        assertThat(processing.observeStatus("a").first()).isEqualTo(ProcessingStatus.Done(isMissingSpeakers = true))
    }
}
