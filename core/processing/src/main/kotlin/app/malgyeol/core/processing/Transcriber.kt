package app.malgyeol.core.processing

import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.TranscriptPiece
import app.malgyeol.core.inference.TranscriptionEngine
import app.malgyeol.core.inference.TranscriptionRequest
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/**
 * 어느 장치로 받아 적을지 정하고, NPU 가 실패하면 끝난 자리부터 CPU 로 잇는다. 처리와 벤치마크가 함께 쓴다.
 *
 * 어느 장치에서 돌았는지는 여기서 정한 것이 아니라 조각마다 엔진이 알린 것([EngineEvent.Chunk.placement])이다.
 */
class Transcriber @Inject constructor(
    private val engine: TranscriptionEngine,
    private val models: VerifiedModels,
    private val settings: ProcessingSettings,
) {
    /** 지금 고를 수 있는 장치. NPU 는 거기에 올릴 모델을 설치해야 고를 수 있다. */
    val choices: Flow<Set<ComputeDevice>> = models.observe(ModelRole.NPU_ENCODER).map { npuEncoder ->
        settings.usable.filterTo(mutableSetOf()) { it != ComputeDevice.NPU || npuEncoder != null }
    }

    /** 다음 전사에 쓸 장치. 짧은 녹음은 이것이 NPU 여도 CPU 로 한다. */
    val device: Flow<ComputeDevice> = combine(settings.transcriptionDevice, choices) { chosen, choices ->
        if (chosen in choices) chosen else ComputeDevice.CPU
    }

    /** 지금 NPU 로 할 때 쓸 모델. CPU 로 하기로 했거나 모델이 없으면 null. */
    suspend fun encoder(): VerifiedModel? =
        if (settings.transcriptionDevice.first() == ComputeDevice.NPU) models.find(ModelRole.NPU_ENCODER) else null

    /**
     * [request] 의 자리부터 끝까지 받아 적는다. 장치는 여기서 정하므로 비워 둔다.
     *
     * NPU 가 실패하면 [EngineEvent.NpuFailed] 를 내고 이번에는 끝까지 CPU 로 한다. 녹음하는 중인 소리는 NPU 로만 하고, 할 수 없으면
     * 예외로 끝난다. CPU 로는 소리의 길이만큼 걸려 녹음하는 내내 뜨겁고 배터리를 쓴다. 끝난 뒤에 하는 편이 낫다.
     *
     * @param mayUseNpu 이 녹음에서 NPU 가 이어서 실패했으면 false.
     */
    fun transcribe(request: TranscriptionRequest, mayUseNpu: Boolean = true): Flow<EngineEvent<List<TranscriptPiece>>> = flow {
        val chosen = settings.transcriptionDevice.first()
        val encoder = if (mayUseNpu && request.isWorthNpu) encoder() else null
        if (request.audio.isGrowing) {
            if (encoder == null) throw EngineException(EngineFailure.NPU_FAILED, "녹음하는 동안 쓸 NPU 가 없다")
            return@flow emitAll(openOnNpu(request, encoder))
        }
        if (chosen != ComputeDevice.NPU) return@flow emitAll(engine.transcribe(request.copy(device = chosen)))
        val onCpu = if (encoder == null) request else onNpu(request, encoder) { emit(it) } ?: return@flow
        emitAll(engine.transcribe(onCpu))
    }

    /** NPU 로 연 것에는 거기에 올린 모델을 붙여 알린다. 실패한 것이 파일이 상해서일 수도 있어 다시 확인하게 한다. */
    private fun openOnNpu(request: TranscriptionRequest, encoder: VerifiedModel): Flow<EngineEvent<List<TranscriptPiece>>> =
        engine.transcribe(request.copy(device = ComputeDevice.NPU, npuEncoder = encoder))
            .map { if (it is EngineEvent.Started) it.copy(npuEncoder = encoder) else it }
            .catch { cause ->
                if ((cause as? EngineException)?.failure == EngineFailure.NPU_FAILED) models.reportUnusable(ModelRole.NPU_ENCODER, encoder)
                throw cause
            }

    /** @return 끝까지 갔으면 null, NPU 가 실패했으면 CPU 로 이어서 할 것. */
    private suspend fun onNpu(
        request: TranscriptionRequest,
        encoder: VerifiedModel,
        emit: suspend (EngineEvent<List<TranscriptPiece>>) -> Unit,
    ): TranscriptionRequest? {
        var next = request.startSample
        var failure: EngineException? = null
        openOnNpu(request, encoder)
            .onEach { if (it is EngineEvent.Chunk) next = it.resume.nextSample }
            .catch { cause ->
                // 받는 쪽이 낸 예외는 여기 오지 않는다. 모델이나 소리의 문제는 CPU 로 해도 같다.
                if (cause !is EngineException || cause.failure in SAME_ON_CPU) throw cause
                failure = cause
            }
            .collect(emit)
        val cause = failure ?: return null
        emit(EngineEvent.NpuFailed(cause))
        return request.copy(startSample = next)
    }

    private val TranscriptionRequest.isWorthNpu get() = audio.totalSamples > SHORTEST_ON_NPU_SECONDS * SpeechAudio.SAMPLE_RATE_HZ

    private companion object {
        /**
         * 이보다 짧은 녹음은 NPU 를 여는 데 드는 시간이 더 길어 CPU 가 먼저 끝난다. 이어서 할 때도 남은 길이가 아니라 녹음의 길이로
         * 본다. encoder 의 정밀도가 달라 글이 조금 다를 수 있으므로, 끊겼는지에 따라 끝부분의 글이 달라지지 않게 한다.
         * 잰 값은 docs/HARDWARE_ACCELERATION.md 의 「전사 전체」.
         */
        const val SHORTEST_ON_NPU_SECONDS = 13

        val SAME_ON_CPU = setOf(EngineFailure.MODEL_MISSING, EngineFailure.MODEL_UNUSABLE, EngineFailure.AUDIO_UNREADABLE)
    }
}
