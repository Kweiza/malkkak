package app.malgyeol.feature.settings.models

import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineEvent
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
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.processing.ProcessingSettings
import app.malgyeol.core.processing.Transcriber
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 「빠른 전사」를 설치하면 전사가 어떻게 달라지는지. 전사 장치는 여기서 고르지 않는다.
 * 고른 것을 지키는 것과 짧은 녹음, NPU 가 실패한 때는 `TranscriberTest` 가 본다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FastTranscriptionTest {
    private val status = MutableStateFlow(absent(ModelId.NPU_ENCODER))
    private val engine = Engine()
    private val transcriber =
        Transcriber(engine, Models(status), ProcessingSettings(RuntimeEnvironment.getApplication(), DirectEdits, { true }))

    @Test
    fun `설치가 끝나면 고르지 않아도 다음 전사부터 NPU 로 하고, 끊기지 않고 돌던 전사는 하던 장치로 끝낸다`() = runBlocking<Unit> {
        assertThat(transcriber.device.first()).isEqualTo(ComputeDevice.CPU)

        val running = mutableListOf<EngineEvent<List<TranscriptPiece>>>()
        transcriber.transcribe(request).collect {
            running += it
            if (it is EngineEvent.Chunk) status.value = installed(ModelId.NPU_ENCODER)
        }
        assertThat(engine.requests.single().device).isEqualTo(ComputeDevice.CPU)
        assertThat(running.devices()).containsExactlyElementsIn(List(SECONDS) { ComputeDevice.CPU })
        assertThat(running.last()).isEqualTo(EngineEvent.Finished)

        assertThat(transcriber.device.first()).isEqualTo(ComputeDevice.NPU)
        val next = transcriber.transcribe(request).toList()
        assertThat(engine.requests).hasSize(2)
        assertThat(engine.requests.last().npuEncoder?.id).isEqualTo(ModelId.NPU_ENCODER.key)
        assertThat(next.devices()).containsExactlyElementsIn(List(SECONDS) { ComputeDevice.NPU })
    }

    private val request =
        TranscriptionRequest(VerifiedModel(File("asr"), "asr", "r1", "q8_0", "aaa"), SpeechAudio(File("없음"), SECONDS * 16_000L))

    private fun List<EngineEvent<*>>.devices() = filterIsInstance<EngineEvent.Chunk<*>>().map { it.placement.device }

    /** 앱이 모델 관리와 처리기를 잇는 것(`InstalledVerifiedModels`)과 같은 일을 한다. */
    private class Models(private val status: Flow<ModelStatus>) : VerifiedModels {
        override fun observe(role: ModelRole): Flow<VerifiedModel?> {
            check(role == ModelRole.NPU_ENCODER)
            return status.map { model -> model.installed?.run { VerifiedModel(file, id.key, revision, precision, sha256) } }
        }

        override suspend fun find(role: ModelRole) = observe(role).first()
        override fun reportUnusable(role: ModelRole, model: VerifiedModel) = error("이 시험의 엔진은 실패하지 않는다")
    }

    /** 1초를 한 조각으로 낸다. */
    private class Engine : TranscriptionEngine {
        val requests = mutableListOf<TranscriptionRequest>()

        override fun transcribe(request: TranscriptionRequest): Flow<EngineEvent<List<TranscriptPiece>>> = flow {
            requests += request
            emit(EngineEvent.Started(EngineReport("q8_0", "가짜", "설정", request.device.name)))
            val placement = Placement(request.device, acceleratorShare = null)
            for (end in 16_000L..request.audio.totalSamples step 16_000) {
                emit(EngineEvent.Chunk(listOf(TranscriptPiece(end - 16_000, end, "$end", emptyList())), ResumePoint(end), placement))
            }
            emit(EngineEvent.Finished)
        }
    }

    private companion object {
        const val SECONDS = 20
    }
}
