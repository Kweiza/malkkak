package app.malgyeol.core.processing

import android.util.Log
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.RunState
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
import app.malgyeol.core.inference.SpeakerAttributor
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.TranscriptionEngine
import app.malgyeol.core.inference.TranscriptionRequest
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 줄 선 단계를 하나씩 끝까지 돌린다: 전사 → 저장 → 전사 모델 내리기 → 화자 분리 → 화자 배정 → 저장.
 *
 * 조각마다 결과와 자리를 함께 저장하므로 어디서 끊겨도 저장한 자리부터 잇는다. 상태는 모두
 * [ProcessingRepository] 에 있고 여기에는 두지 않는다. 취소도 거기 적힌 것을 보고 멈춘다.
 */
@Singleton
class RecordingProcessor @Inject constructor(
    private val repository: ProcessingRepository,
    private val models: VerifiedModels,
    private val settings: ProcessingSettings,
    private val transcription: TranscriptionEngine,
    private val diarization: DiarizationEngine,
    private val attributor: SpeakerAttributor,
    private val maker: SpeechAudioMaker,
    private val files: RecordingFiles,
    private val gate: ProcessingGate,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /** 앞서 멈춘 것이 모델을 다 내리기 전에 다음 것이 시작하지 않게 한다. */
    private val turn = Mutex()

    /** 줄이 빌 때까지 돌린다. */
    suspend fun drain() = turn.withLock {
        while (true) process(repository.next() ?: break)
    }

    private suspend fun process(run: ProcessingRunEntity) = coroutineScope {
        val work = launch { attempt(run) }
        val watcher = launch {
            repository.observeRun(run.id).first { it == null || it.state == RunState.CANCELLED }
            work.cancel()
        }
        work.join()
        watcher.cancel()
        // 다음 단계가 같은 소리를 쓴다. 이 녹음에서 할 일이 더 없을 때만 지운다. 다시 만들 수 있다.
        if (repository.next()?.recordingId != run.recordingId) withContext(io) { files.speech(run.recordingId).delete() }
    }

    private suspend fun attempt(run: ProcessingRunEntity) {
        try {
            execute(run)
        } catch (e: CancellationException) {
            throw e
        } catch (e: EngineException) {
            repository.fail(run.id, e, now())
        } catch (e: Exception) {
            // 처리 하나가 잘못돼도 앱과 남은 줄은 살아 있어야 한다. 지워진 녹음이면 적을 행이 없어 그냥 지나간다.
            Log.w(TAG, "${run.stage} 가 실패했다: ${e.withoutMessage()}")
            repository.fail(run.id, EngineException(EngineFailure.INTERNAL, e.javaClass.simpleName, e), now())
        }
    }

    private suspend fun execute(run: ProcessingRunEntity) {
        val role = when (run.stage) {
            RunStage.TRANSCRIBE -> ModelRole.TRANSCRIPTION
            RunStage.DIARIZE -> ModelRole.DIARIZATION
        }
        val model = models.find(role) ?: throw EngineException(EngineFailure.MODEL_MISSING, role.name)
        val audio = withContext(io) {
            val context = currentCoroutineContext()
            maker.make(files.audio(run.recordingId), files.speech(run.recordingId), context::ensureActive)
        }
        val canContinue = run.processedSamples > 0 && run.engine?.modelSha256 == model.sha256
        val device = device(run, canContinue)
        if (!repository.begin(run.id, device, audio, now())) return
        rest(run.id)

        try {
            try {
                runStage(run, model, device, audio, if (canContinue) repository.resumePoint(run) else startOver(run))
            } catch (_: StaleProgressException) {
                runStage(run, model, device, audio, startOver(run))
            }
        } catch (e: EngineException) {
            if (e.failure == EngineFailure.MODEL_UNUSABLE) models.reportUnusable(role, model)
            throw e
        }
    }

    /** 이어서 하는 것은 앞부분을 만든 장치에서 계속한다. 한 녹음에 두 장치의 결과를 섞지 않는다. */
    private suspend fun device(run: ProcessingRunEntity, canContinue: Boolean): ComputeDevice = when (run.stage) {
        RunStage.TRANSCRIBE -> run.requestedDevice.takeIf { canContinue } ?: settings.transcriptionDevice.first()
        RunStage.DIARIZE -> ComputeDevice.CPU
    }

    private suspend fun startOver(run: ProcessingRunEntity): ResumePoint {
        if (run.processedSamples > 0) repository.reset(run.id, now())
        return ResumePoint(0)
    }

    private suspend fun runStage(
        run: ProcessingRunEntity,
        model: VerifiedModel,
        device: ComputeDevice,
        audio: SpeechAudio,
        from: ResumePoint,
    ) {
        when (run.stage) {
            RunStage.TRANSCRIBE -> {
                val request = TranscriptionRequest(
                    model, device, audio, run.language, run.style ?: TranscriptStyle.VERBATIM, from.nextSample,
                )
                val placement = follow(run, model, from, transcription.transcribe(request)) {
                    repository.savePieces(run.id, it.output, it.resume.nextSample, now())
                }
                repository.finishTranscription(run.id, placement, now())
            }
            RunStage.DIARIZE -> {
                val placement = follow(run, model, from, diarization.diarize(DiarizationRequest(model, audio, from))) {
                    repository.saveActivity(run.id, it.output, it.resume, now())
                }
                val attribution = attributor.attribute(repository.words(run.recordingId), repository.activity(run.id))
                repository.finishDiarization(run, placement, attribution, now())
            }
        }
    }

    /** 엔진이 내는 것을 차례로 저장한다. 저장하고 쉬는 동안에는 엔진도 기다린다. */
    private suspend fun <T> follow(
        run: ProcessingRunEntity,
        model: VerifiedModel,
        from: ResumePoint,
        events: Flow<EngineEvent<T>>,
        save: suspend (EngineEvent.Chunk<T>) -> Unit,
    ): Placement {
        var placement: Placement? = null
        try {
            events.collect { event ->
                when (event) {
                    is EngineEvent.Started -> {
                        if (from.nextSample > 0 && !run.isMadeBy(event.report)) throw StaleProgressException()
                        repository.setEngine(run.id, model, event.report, now())
                    }
                    is EngineEvent.Chunk -> {
                        save(event)
                        rest(run.id)
                    }
                    is EngineEvent.Finished -> placement = event.placement
                }
            }
        } catch (e: EngineException) {
            if (e.failure == EngineFailure.STATE_REJECTED && from.nextSample > 0) throw StaleProgressException()
            throw e
        }
        return checkNotNull(placement) { "엔진이 끝을 알리지 않았다" }
    }

    /** 뜨겁거나 녹음하는 동안 여기서 기다린다. */
    private suspend fun rest(runId: Long) {
        var hasPaused = false
        gate.blockedBy.transformWhile { emit(it); it != null }.collect { reason ->
            if (reason != null) {
                hasPaused = true
                repository.pause(runId, reason, now())
            } else if (hasPaused) {
                repository.unpause(runId, now())
            }
        }
    }

    private fun now() = System.currentTimeMillis()

    private companion object {
        const val TAG = "Processing"
    }
}

/** 저장된 앞부분을 지금 엔진이 이어 갈 수 없다. 섞어 붙이지 않고 처음부터 다시 한다. */
private class StaleProgressException : Exception()

private fun ProcessingRunEntity.isMadeBy(report: EngineReport): Boolean =
    engine?.run { precision == report.precision && runtime == report.runtime && settings == report.settings } == true
