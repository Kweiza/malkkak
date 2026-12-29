package app.malgyeol.core.database.model

import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.TranscriptStyle

/**
 * @property language null 이면 자동으로 알아낸다.
 * @property hasSpeakers 누가 말했는지도 나눈다. 아니면 모든 말의 화자가 「모름」이다.
 * @property usesWords 받아 적을 때 자주 쓰는 단어를 쓴다.
 */
data class TranscriptOptions(
    val language: String? = "ko",
    val style: TranscriptStyle = TranscriptStyle.VERBATIM,
    val hasSpeakers: Boolean = true,
    val usesWords: Boolean = true,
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

/** 단계는 순서대로 하므로, 아직 끝나지 않은 첫 단계가 곧 지금의 상태다. */
internal fun statusOf(runs: List<ProcessingRunEntity>): ProcessingStatus {
    if (runs.isEmpty()) return ProcessingStatus.None
    val run = runs.sortedBy { it.id }.firstOrNull { it.state != RunState.DONE } ?: return ProcessingStatus.Done()
    val progress = if (run.totalSamples > 0) (run.processedSamples.toFloat() / run.totalSamples).coerceIn(0f, 1f) else 0f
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
