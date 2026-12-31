package app.malgyeol.core.database.model

import app.malgyeol.core.database.dao.DeviceSamples
import app.malgyeol.core.database.entity.EngineStamp
import app.malgyeol.core.database.entity.ModelStamp
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.TranscriptStyle

/**
 * @property language null 이면 자동으로 알아낸다.
 * @property hasSpeakers 누가 말했는지도 나눈다. 아니면 모든 말의 화자가 「모름」이다.
 * @property usesWords 받아 적을 때 자주 쓰는 단어를 쓴다.
 * @property rehearsMissed 말소리가 있는데 글이 빠진 자리를 다시 듣는다.
 */
data class TranscriptOptions(
    val language: String? = "ko",
    val style: TranscriptStyle = TranscriptStyle.VERBATIM,
    val hasSpeakers: Boolean = true,
    val usesWords: Boolean = true,
    val rehearsMissed: Boolean = false,
)

/** 녹음 하나의 처리가 어디쯤인가. */
sealed interface ProcessingStatus {
    /** 전사를 청한 적이 없다. */
    data object None : ProcessingStatus

    /** 아직 끝나지 않은 단계 하나의 상태. [progress] 는 그 단계 안에서의 0~1 이다. */
    sealed interface Unfinished : ProcessingStatus {
        val stage: RunStage
        val progress: Float
    }

    data class Queued(override val stage: RunStage, override val progress: Float) : Unfinished
    data class Running(override val stage: RunStage, override val progress: Float) : Unfinished
    data class Paused(override val stage: RunStage, override val progress: Float, val reason: PauseReason) : Unfinished
    data class Failed(override val stage: RunStage, override val progress: Float, val failure: EngineFailure) : Unfinished
    data class Cancelled(override val stage: RunStage, override val progress: Float) : Unfinished

    /** @property isMissingSpeakers 화자를 나누기로 했지만 모델이 없었거나 도중에 그만두어 글만 있다. */
    data class Done(val isMissingSpeakers: Boolean = false) : ProcessingStatus
}

/** 도는 중인 단계가 어디까지 풀었나. 글이 덜 정해진 조각이 있으면 저장한 자리보다 앞선다. */
internal data class Reached(val runId: Long, val sample: Long)

/** 단계는 순서대로 하므로, 아직 끝나지 않은 첫 단계가 곧 지금의 상태다. 멈춘 단계의 진행률은 이어 할 자리, 곧 저장한 자리다. */
internal fun statusOf(runs: List<ProcessingRunEntity>, reached: Reached? = null): ProcessingStatus {
    if (runs.isEmpty()) return ProcessingStatus.None
    val run = runs.sortedBy { it.id }.firstOrNull { it.state != RunState.DONE } ?: return ProcessingStatus.Done()
    val isGoing = run.state == RunState.RUNNING || run.state == RunState.PAUSED
    val sample = if (isGoing && reached?.runId == run.id) maxOf(run.processedSamples, reached.sample) else run.processedSamples
    val progress = if (run.totalSamples > 0) (sample.toFloat() / run.totalSamples).coerceIn(0f, 1f) else 0f
    return when (run.state) {
        RunState.QUEUED -> ProcessingStatus.Queued(run.stage, progress)
        RunState.RUNNING -> ProcessingStatus.Running(run.stage, progress)
        RunState.PAUSED -> ProcessingStatus.Paused(run.stage, progress, run.pauseReason ?: PauseReason.INTERRUPTED)
        RunState.FAILED -> ProcessingStatus.Failed(run.stage, progress, run.errorCode ?: EngineFailure.INTERNAL)
        RunState.CANCELLED -> ProcessingStatus.Cancelled(run.stage, progress)
        RunState.SKIPPED -> ProcessingStatus.Done(isMissingSpeakers = true)
        RunState.DONE -> ProcessingStatus.Done()
    }
}

/**
 * 한 단계를 무엇으로 했나. 엔진이 조각마다 알린 것이고, 고른 장치가 아니다.
 *
 * @property npuModel NPU 가 만든 조각이 하나라도 있을 때만 있다.
 * @property device 조각마다의 장치를 합친 것. 화자 나누기는 조각을 따로 남기지 않아 이것만 있다.
 * @property millisByDevice 전사에만 있다. 장치마다 받아 적은 소리의 길이. 어디서 돌았는지 모르는 구간은 null 열쇠에 있다.
 */
data class MadeWith(
    val stage: RunStage,
    val engine: EngineStamp,
    val npuModel: ModelStamp?,
    val device: ComputeDevice?,
    val millisByDevice: Map<ComputeDevice?, Long>,
)

/** [devices] 는 전사의 구간을 센 것이다. 저장한 결과가 없으면 null. */
internal fun madeWithOf(run: ProcessingRunEntity, devices: List<DeviceSamples>): MadeWith? {
    val engine = run.engine.takeIf { run.processedSamples > 0 } ?: return null
    val millis = devices.takeIf { run.stage == RunStage.TRANSCRIBE }.orEmpty()
        .associate { it.device to SpeechAudio.samplesToMillis(it.samples) }
    return MadeWith(run.stage, engine, run.npuModel.takeIf { ComputeDevice.NPU in millis }, run.usedDevice, millis)
}
