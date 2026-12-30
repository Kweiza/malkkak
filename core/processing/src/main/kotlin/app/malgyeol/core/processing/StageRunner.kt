package app.malgyeol.core.processing

import android.util.Log
import app.malgyeol.core.database.DictionaryRepository
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.inference.DiarizationEngine
import app.malgyeol.core.inference.DiarizationRequest
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.EngineReport
import app.malgyeol.core.inference.ListedWord
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.TranscriptionRequest
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.processing.measure.EngineDiagnostics
import app.malgyeol.core.processing.measure.EngineMeter
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

/**
 * 한 단계의 엔진을 소리의 끝까지 돌리며, 나오는 것과 이어 갈 자리를 함께 저장한다. 처리([RecordingProcessor])와 미리 하기([HeadStart])가 함께 쓴다.
 *
 * 단계를 끝맺고 다음으로 넘어가는 일은 부르는 쪽이 한다.
 */
class StageRunner @Inject constructor(
    private val repository: ProcessingRepository,
    private val dictionary: DictionaryRepository,
    private val transcriber: Transcriber,
    private val diarization: DiarizationEngine,
    private val meter: EngineMeter,
    private val diagnostics: EngineDiagnostics,
) {
    /**
     * @param from 저장해 둔 자리. [audio] 는 여기부터만 들어 있어도 된다.
     * @param onStep 조각을 하나 풀 때마다 불린다. 돌아오지 않는 동안에는 엔진도 쉰다.
     * @throws StaleProgressException 저장된 앞부분을 지금 엔진이 이어 갈 수 없다.
     */
    suspend fun run(
        run: ProcessingRunEntity,
        model: VerifiedModel,
        audio: SpeechAudio,
        from: ResumePoint,
        onStep: suspend (reachedSample: Long) -> Unit = {},
    ) = when (run.stage) {
        RunStage.TRANSCRIBE -> {
            val request = TranscriptionRequest(
                model, audio, run.language, run.style ?: TranscriptStyle.VERBATIM, from.nextSample, words(run, from),
                rehearsMissed = run.rehearsMissed,
            )
            // 앞부분을 다른 장치가 했어도 잇는다. decoder 와 구간을 나누는 자리가 같아 글이 겹치거나 빠지지 않는다.
            val events = transcriber.transcribe(request, mayUseNpu = run.npuFailures < MAX_NPU_FAILURES)
            follow(run, model, audio, from, events, onStep) {
                repository.savePieces(run.id, it.output, it.resume.nextSample, it.placement, now())
            }
        }
        RunStage.DIARIZE -> follow(run, model, audio, from, diarization.diarize(DiarizationRequest(model, audio, from)), onStep) {
            repository.saveActivity(run.id, it.output, it.resume, it.placement, now())
        }
    }

    /**
     * 받아 적을 때 쓸 단어. 처음 시작할 때 단어장을 베껴 두고 끝까지 그것을 쓴다. 한 전사의 앞뒤가 다른 단어로 적히지 않는다.
     *
     * 베껴 둔 것으로 이어도 엔진이 고르는 규칙이 바뀌었으면 지문이 달라진다. 그때는 [follow] 가 이어 갈 수 없다고 한다.
     */
    private suspend fun words(run: ProcessingRunEntity, from: ResumePoint): List<ListedWord> {
        if (from.nextSample > 0) return repository.savedWords(run.id)
        val words = if (run.usesWords) dictionary.listedFor(run.recordingId) else emptyList()
        return words.also { repository.saveWords(run.id, it) }
    }

    /** 엔진이 내는 것을 차례로 저장한다. 저장하고 쉬는 동안에는 엔진도 기다린다. */
    private suspend fun <T> follow(
        run: ProcessingRunEntity,
        model: VerifiedModel,
        audio: SpeechAudio,
        from: ResumePoint,
        events: Flow<EngineEvent<T>>,
        onStep: suspend (reachedSample: Long) -> Unit,
        save: suspend (EngineEvent.Chunk<T>) -> Unit,
    ) {
        var isFinished = false
        val measured = meter.measure(events, model, from.nextSample) {
            // 녹음에 양보하며 돌고 확정되지 않은 조각은 버린 것이라, 이 기기의 빠르기로 보여 줄 값이 아니다.
            if (!audio.isGrowing) diagnostics.save(run.stage, it)
        }
        try {
            measured.collect { event ->
                when (event) {
                    is EngineEvent.Started -> {
                        if (from.nextSample > 0 && !run.isMadeBy(event.report)) throw StaleProgressException()
                        repository.setEngine(run.id, model, event, now())
                    }
                    is EngineEvent.Chunk -> save(event)
                    is EngineEvent.Step -> onStep(event.reachedSample)
                    is EngineEvent.NpuFailed -> {
                        val failure = event.cause.failure
                        Log.w(TAG, "NPU 가 실패해 CPU 로 잇는다: $failure")
                        repository.addNpuFailure(run.id, now())
                    }
                    EngineEvent.Finished -> isFinished = true
                }
            }
        } catch (e: EngineException) {
            if (e.failure == EngineFailure.STATE_REJECTED && from.nextSample > 0) throw StaleProgressException()
            throw e
        }
        check(isFinished) { "엔진이 끝을 알리지 않았다" }
    }

    private fun now() = System.currentTimeMillis()

    private companion object {
        const val TAG = "Processing"

        /** 이만큼 이어서 실패하면 그 녹음은 끝까지 CPU 로 한다. */
        const val MAX_NPU_FAILURES = 2
    }
}

/** 저장된 앞부분을 지금 엔진이 이어 갈 수 없다. 섞어 붙이지 않고 처음부터 다시 해야 한다. */
internal class StaleProgressException : Exception()

internal val RunStage.role: ModelRole
    get() = when (this) {
        RunStage.TRANSCRIBE -> ModelRole.TRANSCRIPTION
        RunStage.DIARIZE -> ModelRole.DIARIZATION
    }

/** 앞부분을 만든 모델과 같아 저장한 자리부터 이어도 된다. */
internal fun ProcessingRunEntity.continuesWith(model: VerifiedModel): Boolean =
    processedSamples > 0 && engine?.modelSha256 == model.sha256

private fun ProcessingRunEntity.isMadeBy(report: EngineReport): Boolean =
    engine?.run { precision == report.precision && runtime == report.runtime && settings == report.settings } == true
