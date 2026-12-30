package app.malgyeol.core.processing

import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.EngineReport
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.TranscriptPiece
import app.malgyeol.core.inference.TranscriptionEngine
import app.malgyeol.core.inference.TranscriptionRequest
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** NPU 를 언제 쓰고, 실패하면 어떻게 잇는지. NPU 는 기기에만 있어 엔진은 가짜다. */
class TranscriberTest {
    @get:Rule val folder = TemporaryFolder()

    private val npu = MutableStateFlow<VerifiedModel?>(VerifiedModel(File("w8"), "npu", "r1", "w8", "ccc"))
    private val speech = VerifiedModel(File("asr.gguf"), "asr", "r1", "q8_0", "aaa")
    private val unusable = mutableListOf<String>()
    private val settings by lazy { ProcessingSettings(folder.settingsFile("s")) }
    private val engine = Engine()
    private val transcriber by lazy {
        Transcriber(
            engine,
            object : VerifiedModels {
                override fun observe(role: ModelRole): Flow<VerifiedModel?> = if (role == ModelRole.NPU_ENCODER) npu else MutableStateFlow(speech)
                override suspend fun find(role: ModelRole) = observe(role).first()
                override fun reportUnusable(role: ModelRole, model: VerifiedModel) { unusable += model.id }
            },
            settings,
        )
    }

    private fun request(samples: Long, from: Long = 0) = TranscriptionRequest(speech, SpeechAudio(File("없음"), samples), startSample = from)

    private fun run(samples: Long = seconds(20), from: Long = 0, mayUseNpu: Boolean = true) =
        runBlocking { transcriber.transcribe(request(samples, from), mayUseNpu).toList() }

    private fun seconds(count: Int) = count * 16_000L

    @Test
    fun `녹음이 13초보다 길고 모델이 있을 때만 NPU 로 한다`() {
        fun device(samples: Long, from: Long = 0, mayUseNpu: Boolean = true): ComputeDevice {
            engine.requests.clear()
            run(samples, from, mayUseNpu)
            return engine.requests.single().device
        }
        assertThat(device(seconds(13))).isEqualTo(ComputeDevice.CPU)
        assertThat(device(seconds(13) + 1)).isEqualTo(ComputeDevice.NPU)
        assertThat(engine.requests.single().npuEncoder).isEqualTo(npu.value)
        // 10초만 남았어도 앞을 한 장치로 끝까지 한다. 끊겼는지에 따라 글이 달라지면 안 된다.
        assertThat(device(seconds(3600), from = seconds(3590))).isEqualTo(ComputeDevice.NPU)
        assertThat(device(seconds(60), mayUseNpu = false)).isEqualTo(ComputeDevice.CPU)
        runBlocking { settings.setTranscriptionDevice(ComputeDevice.CPU) }
        assertThat(device(seconds(60))).isEqualTo(ComputeDevice.CPU)
        runBlocking { settings.setTranscriptionDevice(ComputeDevice.NPU) }
        npu.value = null
        assertThat(device(seconds(60))).isEqualTo(ComputeDevice.CPU)
    }

    @Test
    fun `고를 수 있는 장치와 다음 전사를 할 장치는 모델을 설치하고 지우는 대로 바뀐다`() = runBlocking<Unit> {
        assertThat(transcriber.choices.first()).containsExactly(ComputeDevice.CPU, ComputeDevice.NPU)
        assertThat(transcriber.device.first()).isEqualTo(ComputeDevice.NPU)
        npu.value = null
        assertThat(transcriber.choices.first()).containsExactly(ComputeDevice.CPU)
        assertThat(transcriber.device.first()).isEqualTo(ComputeDevice.CPU)
    }

    @Test
    fun `NPU 로 연 것에는 거기에 올린 모델을 붙여 알린다`() {
        assertThat((run().first() as EngineEvent.Started).npuEncoder).isEqualTo(npu.value)
        assertThat((run(mayUseNpu = false).first() as EngineEvent.Started).npuEncoder).isNull()
    }

    @Test
    fun `열지 못하면 처음부터, 도중에 실패하면 그 자리부터 CPU 로 이어 빠지거나 겹치는 곳이 없다`() {
        val whole = run(mayUseNpu = false).pieces()
        for (made in 0..19) {
            engine.requests.clear()
            engine.npuFailsAfter = made
            val events = run()
            assertThat(engine.requests.map { it.device to it.startSample })
                .containsExactly(ComputeDevice.NPU to 0L, ComputeDevice.CPU to seconds(made)).inOrder()
            assertThat(events.pieces()).isEqualTo(whole)
            assertThat(events.filterIsInstance<EngineEvent.Chunk<*>>().map { it.placement.device })
                .isEqualTo(List(20) { if (it < made) ComputeDevice.NPU else ComputeDevice.CPU })
            assertThat(events.filterIsInstance<EngineEvent.NpuFailed>().single().cause.detail).isEqualTo("DSP 가 없다")
            // 받는 쪽은 실패한 것을 CPU 를 열기 전에 안다.
            assertThat(events.indexOfFirst { it is EngineEvent.NpuFailed })
                .isLessThan(events.indexOfLast { it is EngineEvent.Started })
            assertThat(events.last()).isEqualTo(EngineEvent.Finished)
        }
    }

    @Test
    fun `NPU 가 실패해 CPU 로 이어도 빠진 말을 다시 듣는 것은 같다`() {
        engine.npuFailsAfter = 3
        for (rehears in listOf(true, false)) {
            engine.requests.clear()
            runBlocking { transcriber.transcribe(request(seconds(20)).copy(rehearsMissed = rehears)).toList() }
            assertThat(engine.requests.map { it.device to it.rehearsMissed })
                .containsExactly(ComputeDevice.NPU to rehears, ComputeDevice.CPU to rehears).inOrder()
        }
    }

    @Test
    fun `NPU 로 하던 엔진이 죽거나 메모리가 모자라도 CPU 로 잇고, 모델을 다시 확인하는 것은 NPU 가 실패했을 때뿐이다`() {
        engine.npuFailsAfter = 2
        for (failure in listOf(EngineFailure.ENGINE_DIED, EngineFailure.OUT_OF_MEMORY, EngineFailure.INFERENCE_FAILED)) {
            engine.npuFailure = EngineException(failure, "시험")
            assertThat(run().pieces()).hasSize(20)
        }
        assertThat(unusable).isEmpty()
        engine.npuFailure = EngineException(EngineFailure.NPU_FAILED, "시험")
        run()
        assertThat(unusable).containsExactly("npu")
    }

    @Test
    fun `녹음하는 동안 NPU 가 실패하면 CPU 로 잇지 않고, 모델은 다시 확인하게 한다`() {
        engine.npuFailsAfter = 2
        val growing = TranscriptionRequest(speech, SpeechAudio(File("없음"), seconds(20), isGrowing = true))
        val thrown = assertThrows(EngineException::class.java) { runBlocking { transcriber.transcribe(growing).toList() } }
        assertThat(thrown.failure).isEqualTo(EngineFailure.NPU_FAILED)
        assertThat(engine.requests).hasSize(1)
        assertThat(unusable).containsExactly("npu")
    }

    @Test
    fun `CPU 로 해도 같을 실패와 CPU 의 실패는 그대로 알린다`() {
        for (failure in listOf(EngineFailure.MODEL_MISSING, EngineFailure.MODEL_UNUSABLE, EngineFailure.AUDIO_UNREADABLE)) {
            engine.requests.clear()
            engine.npuFailsAfter = 0
            engine.npuFailure = EngineException(failure, "시험")
            assertThat(assertThrows(EngineException::class.java) { run() }.failure).isEqualTo(failure)
            assertThat(engine.requests).hasSize(1)
        }
        engine.npuFailure = EngineException(EngineFailure.NPU_FAILED, "시험")
        engine.cpuFailure = EngineException(EngineFailure.OUT_OF_MEMORY, "시험")
        assertThat(assertThrows(EngineException::class.java) { run() }.failure).isEqualTo(EngineFailure.OUT_OF_MEMORY)
    }

    @Test
    fun `받는 쪽이 저장하지 못한 것을 NPU 의 실패로 여기지 않는다`() {
        for (problem in listOf(IOException("저장 실패"), EngineException(EngineFailure.INTERNAL, "저장 실패"))) {
            engine.requests.clear()
            val thrown = assertThrows(problem.javaClass) {
                runBlocking { transcriber.transcribe(request(seconds(20))).collect { if (it is EngineEvent.Chunk) throw problem } }
            }
            assertThat(thrown.message).isEqualTo(problem.message)
            assertThat(engine.requests).hasSize(1)
        }
    }

    @Test
    fun `NPU 로 하다가 그만두면 CPU 로 이어 하지 않는다`() = runBlocking<Unit> {
        engine.npuHangsAfter = 1
        assertThat(transcriber.transcribe(request(seconds(20))).take(2).toList()).hasSize(2)
        assertThat(engine.requests).hasSize(1)
    }

    private fun List<EngineEvent<List<TranscriptPiece>>>.pieces() =
        filterIsInstance<EngineEvent.Chunk<List<TranscriptPiece>>>().flatMap { it.output }

    /** 1초를 한 조각으로 낸다. */
    private class Engine : TranscriptionEngine {
        val requests = mutableListOf<TranscriptionRequest>()

        /** NPU 는 이번에 이만큼 만들고 실패한다. 0 이면 열지 못한다. */
        var npuFailsAfter = Int.MAX_VALUE
        var npuHangsAfter = Int.MAX_VALUE
        var npuFailure = EngineException(EngineFailure.NPU_FAILED, "DSP 가 없다")
        var cpuFailure: EngineException? = null

        override fun transcribe(request: TranscriptionRequest): Flow<EngineEvent<List<TranscriptPiece>>> = flow {
            requests += request
            val isOnNpu = request.device == ComputeDevice.NPU
            if (isOnNpu && npuFailsAfter == 0) throw npuFailure
            if (!isOnNpu) cpuFailure?.let { throw it }
            emit(EngineEvent.Started(EngineReport("q8_0", "가짜", "설정", request.device.name)))
            var made = 0
            for (begin in request.startSample until request.audio.totalSamples step 16_000) {
                if (isOnNpu && made == npuFailsAfter) throw npuFailure
                if (isOnNpu && made == npuHangsAfter) awaitCancellation()
                val end = minOf(begin + 16_000, request.audio.totalSamples)
                val placement = if (isOnNpu) Placement(ComputeDevice.NPU, null) else Placement(ComputeDevice.CPU, 0.0)
                emit(EngineEvent.Chunk(listOf(TranscriptPiece(begin, end, "$begin", emptyList())), ResumePoint(end), placement))
                made++
            }
            emit(EngineEvent.Finished)
        }
    }
}
