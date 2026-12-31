package app.malgyeol.core.processing.measure

import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.wav.WavWriter
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.DiarizationEngine
import app.malgyeol.core.inference.DiarizationRequest
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.EngineReport
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.SpeakerActivity
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.TranscriptPiece
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.TranscriptionEngine
import app.malgyeol.core.inference.TranscriptionRequest
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.processing.EngineTurn
import app.malgyeol.core.processing.Power
import app.malgyeol.core.processing.PowerMonitor
import app.malgyeol.core.processing.ProcessingGate
import app.malgyeol.core.processing.ProcessingSettings
import app.malgyeol.core.processing.R
import app.malgyeol.core.processing.SpeechAudioMaker
import app.malgyeol.core.processing.SpokenLanguage
import app.malgyeol.core.processing.Transcriber
import app.malgyeol.core.processing.settingsFile
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BenchmarkTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = RuntimeEnvironment.getApplication()
    private val files by lazy { RecordingFiles(folder.newFolder("recordings")) }
    private val gate = MutableStateFlow<PauseReason?>(null)
    private val turn = EngineTurn()
    private val installed = listOf(ModelRole.TRANSCRIPTION, ModelRole.DIARIZATION).associateWith { VerifiedModel(File(it.name), it.name, "r1", "q8_0", "해시") }.toMutableMap()
    private val requests = mutableListOf<Any>()

    /** 전사 엔진이 내놓을 글. */
    private var text = ""
    private var onChunk = {}

    /** 전사 엔진이 받은 소리에서 가장 큰 표본. */
    private var loudest = 0f

    private object Probe : DeviceProbe {
        private var now = 0L
        override fun clockMillis(): Long = synchronized(this) { now.also { now += 100 } }
        override fun thermalStatus() = 0
        override fun appMemoryBytes(): Long? = null
        override fun engineMemoryBytes(): Long? = null
    }

    private fun <T> events(audio: SpeechAudio, output: T): Flow<EngineEvent<T>> = flow {
        emit(EngineEvent.Started(EngineReport("q8_0", "가짜", "설정", "CPU")))
        onChunk()
        emit(EngineEvent.Chunk(output, ResumePoint(audio.totalSamples), Placement(ComputeDevice.CPU, 0.0)))
        emit(EngineEvent.Step(audio.totalSamples))
        emit(EngineEvent.Finished)
    }

    private val models = object : VerifiedModels {
        override fun observe(role: ModelRole) = flowOf(installed[role])
        override suspend fun find(role: ModelRole) = installed[role]
        override fun reportUnusable(role: ModelRole, model: VerifiedModel) = Unit
    }

    private val transcription = object : TranscriptionEngine {
        override fun transcribe(request: TranscriptionRequest): Flow<EngineEvent<List<TranscriptPiece>>> {
            requests += request
            loudest = loudest(request.audio)
            if (request.device == ComputeDevice.NPU) return flow { throw EngineException(EngineFailure.NPU_FAILED, "DSP 가 없다") }
            return events(request.audio, listOf(TranscriptPiece(0, request.audio.totalSamples, text, emptyList())))
        }
    }

    private val settings by lazy { ProcessingSettings(folder.settingsFile("s")) }
    private val benchmark by lazy {
        Benchmark(
            context, models, settings, Transcriber(transcription, models, settings),
            object : DiarizationEngine {
                override fun diarize(request: DiarizationRequest): Flow<EngineEvent<SpeakerActivity>> {
                    requests += request
                    return events(request.audio, SpeakerActivity(0, 10_000, 8, FloatArray(8)))
                }
            },
            EngineMeter(Probe), turn,
            object : ProcessingGate {
                override val blockedBy: Flow<PauseReason?> = gate
            },
            object : PowerMonitor {
                override val power = flowOf(Power(isPlugged = false, percent = 70))
            },
            SpeechAudioMaker { Long.MAX_VALUE }, files, Dispatchers.IO,
        )
    }

    private fun loudest(audio: SpeechAudio): Float {
        val bytes = ByteBuffer.wrap(audio.file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val starts = SpeechAudio.HEADER_BYTES until bytes.limit() step SpeechAudio.BYTES_PER_SAMPLE
        return starts.maxOf { abs(bytes.getFloat(it)) }
    }

    private fun reference() = context.resources.openRawResource(R.raw.benchmark_reference).use { it.readBytes().decodeToString() }

    private fun problemOf(audio: BenchmarkAudio) = runBlocking {
        (runCatching { benchmark.run(audio) { _, _ -> } }.exceptionOrNull() as BenchmarkException).problem
    }

    @Test
    fun `앱에 든 소리로 재면 CER 이 나오고 쓴 파일은 남지 않는다`() = runBlocking<Unit> {
        text = reference().replace("재입국 충격", "제입국 충격")
        val stages = mutableListOf<RunStage>()
        val report = benchmark.run(BenchmarkAudio.Sample) { stage, _ -> stages += stage }
        assertThat(report.seconds).isWithin(0.01).of(42.6)
        // 표본을 잘못 만들면 무음이 된다. 그러면 CER 이 늘 100% 다.
        assertThat(loudest).isGreaterThan(0.01f)
        assertThat(report.characterErrors!!.errors).isEqualTo(1)
        assertThat(report.transcription.computeMillis).isEqualTo(200) // 조각 하나와 걸음 하나
        assertThat(stages.distinct()).containsExactly(RunStage.TRANSCRIBE, RunStage.DIARIZE).inOrder()
        assertThat(File(context.cacheDir, "benchmark").exists()).isFalse()
        assertThat(turn.mutex.isLocked).isFalse()

        val json = Json.parseToJsonElement(report.toJson()).jsonObject
        val transcription = json.getValue("transcription").jsonObject
        assertThat(transcription.getValue("realTimeFactor").jsonPrimitive.double).isWithin(1e-4).of(0.2 / 42.6)
        assertThat(transcription.getValue("modelSha256").jsonPrimitive.content).isEqualTo("해시")
        assertThat(transcription).doesNotContainKey("peakMemoryBytes") // 모르는 값
        assertThat(report.toJson()).doesNotContain("제입국")
    }

    @Test
    fun `녹음으로 재면 앞 5분만 쓰고 정답이 없다고 CER 을 적지 않는다`() = runBlocking<Unit> {
        val id = "비밀 녹음"
        val format = PcmFormat(16_000)
        files.directory(id).mkdirs()
        val second = ByteArray(format.bytesPerSecond)
        WavWriter.create(files.audio(id), format).run { repeat(310) { append(second, second.size) }; finish() }
        text = "비밀 이야기"
        installed.remove(ModelRole.DIARIZATION)
        val report = benchmark.run(BenchmarkAudio.Recording(id)) { _, _ -> }
        assertThat(report.seconds).isEqualTo(300.0)
        assertThat(report.characterErrors).isNull()
        assertThat(report.diarization).isNull()
        assertThat(requests).hasSize(1)
        for (hidden in listOf("비밀", "characterErrorRate", "diarization", "null")) assertThat(report.toJson()).doesNotContain(hidden)
    }

    @Test
    fun `설정에서 고른 방식으로 재고 앱에 든 소리의 언어만 고정한다`() = runBlocking<Unit> {
        settings.changeDefaults { copy(language = SpokenLanguage.ENGLISH, style = TranscriptStyle.CLEAN, rehearsMissed = true) }
        benchmark.run(BenchmarkAudio.Sample) { _, _ -> }
        val request = requests.filterIsInstance<TranscriptionRequest>().single()
        assertThat(Triple(request.language, request.style, request.rehearsMissed)).isEqualTo(Triple("ko", TranscriptStyle.CLEAN, true))
    }

    @Test
    fun `NPU 로 재려다 실패하면 CPU 로 잰 값이라고 적고 까닭을 남긴다`() = runBlocking<Unit> {
        installed[ModelRole.NPU_ENCODER] = VerifiedModel(File("w8"), "npu", "r1", "w8", "ccc")
        val report = benchmark.run(BenchmarkAudio.Sample) { _, _ -> }
        assertThat(requests.filterIsInstance<TranscriptionRequest>().map { it.device })
            .containsExactly(ComputeDevice.NPU, ComputeDevice.CPU).inOrder()
        assertThat(report.transcription.device).isEqualTo(ComputeDevice.CPU)
        assertThat(report.transcription.audioMillisByDevice).containsExactly(ComputeDevice.CPU, report.transcription.audioMillis)
        assertThat(report.transcription.npuModel).isNull()
        assertThat(report.toJson()).contains("\"npuFailure\": \"NPU_FAILED: DSP 가 없다\"")
    }

    @Test
    fun `다른 일을 하고 있거나 할 수 없으면 까닭을 말한다`() {
        runBlocking { turn.mutex.lock() }
        assertThat(problemOf(BenchmarkAudio.Sample)).isEqualTo(BenchmarkProblem.BUSY)
        assertThat(turn.mutex.isLocked).isTrue() // 남의 차례를 풀지 않는다
        turn.mutex.unlock()

        gate.value = PauseReason.HEAT
        assertThat(problemOf(BenchmarkAudio.Sample)).isEqualTo(BenchmarkProblem.HEAT)
        gate.value = null
        onChunk = { gate.value = PauseReason.RECORDING; Thread.sleep(200) }
        assertThat(problemOf(BenchmarkAudio.Sample)).isEqualTo(BenchmarkProblem.RECORDING)
        gate.value = null
        installed.clear()
        assertThat(problemOf(BenchmarkAudio.Sample)).isEqualTo(BenchmarkProblem.MODEL_MISSING)
        assertThat(turn.mutex.isLocked).isFalse()
    }

    @Test
    fun `글자 오류는 띄어쓰기와 문장부호를 세지 않는다`() {
        fun errors(reference: String, hypothesis: String) = characterErrors(reference, hypothesis).run { errors to referenceLength }
        assertThat(errors("안녕하세요, 여러분!", "안녕 하세요 여러분")).isEqualTo(0 to 8)
        assertThat(errors("가나다", "가다")).isEqualTo(1 to 3)
        assertThat(errors("가나다", "가나라다")).isEqualTo(1 to 3)
        assertThat(errors("가나다", "")).isEqualTo(3 to 3)
        assertThat(errors("ABC", "abd")).isEqualTo(1 to 3)
        // 자모를 풀어 쓴 글도 같은 글이다.
        assertThat(errors("한글", "\u1112\u1161\u11AB\u1100\u1173\u11AF")).isEqualTo(0 to 2)
    }

    @Test
    fun `커널이 적은 물리 메모리를 읽는다`() {
        assertThat(residentBytesIn(sequenceOf("Name:\ta", "VmHWM:\t  900 kB", "VmRSS:\t  123456 kB"))).isEqualTo(123_456L * 1024)
        assertThat(residentBytesIn(sequenceOf("Name:\ta"))).isNull()
    }
}
