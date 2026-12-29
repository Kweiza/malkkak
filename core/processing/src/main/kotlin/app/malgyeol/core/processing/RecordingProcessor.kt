package app.malgyeol.core.processing

import android.util.Log
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.DictionaryRepository
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.RunState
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
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.SpeakerActivity
import app.malgyeol.core.inference.SpeakerAttributor
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.TranscriptionEngine
import app.malgyeol.core.inference.TranscriptionRequest
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.processing.measure.EngineDiagnostics
import app.malgyeol.core.processing.measure.EngineMeter
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 녹음 하나를 어떻게 끝냈나. */
enum class Settled {
    DONE,

    /** 글로 옮겼지만 화자 나누기 모델이 없어 화자는 나누지 못했다. */
    DONE_WITHOUT_SPEAKERS,
    FAILED,
    WAITS_FOR_CHARGER,
}

/**
 * 엔진을 쓸 차례. 처리와 벤치마크가 함께 쥔다. 앞서 멈춘 것이 모델을 다 내리기 전에 다음 것이 시작하지 않게 한다.
 */
@Singleton
class EngineTurn @Inject constructor() {
    val mutex = Mutex()
}

/**
 * 줄 선 단계를 하나씩 끝까지 돌린다: 전사 → 저장 → 전사 모델 내리기 → 화자 분리 → 화자 배정 → 저장.
 *
 * 조각마다 결과와 자리를 함께 저장하므로 어디서 끊겨도 저장한 자리부터 잇는다. 상태는 모두
 * [ProcessingRepository] 에 있고 여기에는 두지 않는다. 취소도 거기 적힌 것을 보고 멈춘다.
 */
@Singleton
class RecordingProcessor @Inject constructor(
    private val repository: ProcessingRepository,
    private val dictionary: DictionaryRepository,
    private val models: VerifiedModels,
    private val settings: ProcessingSettings,
    private val transcription: TranscriptionEngine,
    private val diarization: DiarizationEngine,
    private val attributor: SpeakerAttributor,
    private val maker: SpeechAudioMaker,
    private val files: RecordingFiles,
    private val gate: ProcessingGate,
    private val charger: ChargerWait,
    private val turn: EngineTurn,
    private val meter: EngineMeter,
    private val diagnostics: EngineDiagnostics,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /** 줄이 빌 때까지 돌린다. 녹음 하나가 끝나거나 멈출 때마다 [onSettled] 를 부른다. 사용자가 취소한 것은 뺀다. */
    suspend fun drain(onSettled: (recordingId: String, Settled) -> Unit = { _, _ -> }) = turn.mutex.withLock {
        while (true) {
            val run = repository.next() ?: break
            process(run)
            val settled = when (val status = repository.observeStatus(run.recordingId).first()) {
                is ProcessingStatus.Done -> when {
                    !status.isMissingSpeakers -> Settled.DONE
                    // 모델이 있는데 나누지 않았으면 사용자가 그만둔 것이다. 알릴 일이 아니다.
                    models.find(ModelRole.DIARIZATION) == null -> Settled.DONE_WITHOUT_SPEAKERS
                    else -> null
                }
                is ProcessingStatus.Failed -> Settled.FAILED
                is ProcessingStatus.Paused -> Settled.WAITS_FOR_CHARGER.takeIf { status.reason == PauseReason.CHARGER }
                else -> null
            }
            if (settled != null) onSettled(run.recordingId, settled)
        }
    }

    private suspend fun process(run: ProcessingRunEntity) = coroutineScope {
        val work = launch { attempt(run) }
        val watcher = launch {
            repository.observeRun(run.id).first { it == null || it.state == RunState.CANCELLED || it.state == RunState.SKIPPED }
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
        } catch (_: NeedsChargerException) {
            repository.hold(run.recordingId, PauseReason.CHARGER, now())
            charger.schedule()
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
        val model = models.find(role)
        if (model == null) {
            // 다 받아 적은 글을 실패로 끝내지 않는다. 화자는 모델을 설치한 뒤에 따로 나눌 수 있다.
            if (run.stage == RunStage.DIARIZE) return skipSpeakers(run)
            throw EngineException(EngineFailure.MODEL_MISSING, role.name)
        }
        val audio = withContext(io) {
            val context = currentCoroutineContext()
            maker.make(files.audio(run.recordingId), files.speech(run.recordingId), checkActive = context::ensureActive)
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
                    model, device, audio, run.language, run.style ?: TranscriptStyle.VERBATIM, from.nextSample, words(run, from),
                )
                val placement = follow(run, model, from, transcription.transcribe(request)) {
                    repository.savePieces(run.id, it.output, it.resume.nextSample, now())
                }
                if (repository.hasDiarization(run.recordingId)) repository.finishTranscription(run.id, placement, now())
                else repository.finishDiarization(run, placement, attribute(run), now())
            }
            RunStage.DIARIZE -> {
                val placement = follow(run, model, from, diarization.diarize(DiarizationRequest(model, audio, from))) {
                    repository.saveActivity(run.id, it.output, it.resume, now())
                }
                repository.finishDiarization(run, placement, attribute(run, repository.activity(run.id)), now())
            }
        }
    }

    /**
     * 받아 적을 때 쓸 단어. 처음 시작할 때 단어장을 베껴 두고 끝까지 그것을 쓴다. 한 전사의 앞뒤가 다른 단어로 적히지 않는다.
     *
     * 베껴 둔 것으로 이어도 엔진이 고르는 규칙이 바뀌었으면 지문이 달라진다. 그때는 [follow] 가 처음부터 다시 하게 한다.
     */
    private suspend fun words(run: ProcessingRunEntity, from: ResumePoint): List<ListedWord> {
        if (from.nextSample > 0) return repository.savedWords(run.id)
        val words = if (run.usesWords) dictionary.listedFor(run.recordingId) else emptyList()
        return words.also { repository.saveWords(run.id, it) }
    }

    private suspend fun skipSpeakers(run: ProcessingRunEntity) = repository.skipDiarization(run, attribute(run), now())

    /** 단어마다 화자를 붙인다. [activity] 가 비었으면 모두 「모름」이 된다. */
    private suspend fun attribute(run: ProcessingRunEntity, activity: Flow<SpeakerActivity> = emptyFlow()): Attribution =
        attributor.attribute(repository.words(run.recordingId), activity)

    /** 엔진이 내는 것을 차례로 저장한다. 저장하고 쉬는 동안에는 엔진도 기다린다. */
    private suspend fun <T> follow(
        run: ProcessingRunEntity,
        model: VerifiedModel,
        from: ResumePoint,
        events: Flow<EngineEvent<T>>,
        save: suspend (EngineEvent.Chunk<T>) -> Unit,
    ): Placement {
        var placement: Placement? = null
        val measured = meter.measure(events, model, from.nextSample) { diagnostics.save(run.stage, it) }
        try {
            measured.collect { event ->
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

    /** 뜨겁거나 녹음하는 동안 여기서 기다린다. 배터리가 모자라면 기다리지 않고 물러난다. */
    private suspend fun rest(runId: Long) {
        var hasPaused = false
        gate.blockedBy.transformWhile { emit(it); it != null }.collect { reason ->
            if (reason == PauseReason.CHARGER) throw NeedsChargerException()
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

/** 배터리가 모자란다. 충전기를 꽂을 때까지 미룬다. */
private class NeedsChargerException : Exception()

/** 저장된 앞부분을 지금 엔진이 이어 갈 수 없다. 섞어 붙이지 않고 처음부터 다시 한다. */
private class StaleProgressException : Exception()

private fun ProcessingRunEntity.isMadeBy(report: EngineReport): Boolean =
    engine?.run { precision == report.precision && runtime == report.runtime && settings == report.settings } == true
