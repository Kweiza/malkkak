package app.malgyeol.core.processing

import android.database.SQLException
import android.util.Log
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.isDiskFull
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.RunState
import app.malgyeol.core.inference.Attribution
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.SpeakerActivity
import app.malgyeol.core.inference.SpeakerAttributor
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
 * 엔진을 쓸 차례. 처리와 미리 하기와 벤치마크가 엔진을 쓰는 동안만 쥔다. 앞서 멈춘 것이 모델을 다 내리기 전에 다음 것이 시작하지 않게 한다.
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
    private val models: VerifiedModels,
    private val stages: StageRunner,
    private val attributor: SpeakerAttributor,
    private val maker: SpeechAudioMaker,
    private val files: RecordingFiles,
    private val leftBehind: LeftBehind,
    private val gate: ProcessingGate,
    private val charger: ChargerWait,
    private val turn: EngineTurn,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /** 줄은 하나씩만 비운다. */
    private val draining = Mutex()

    /**
     * 줄이 빌 때까지 돌린다. 녹음 하나가 끝나거나 멈출 때마다 [onSettled] 를 부른다. 사용자가 취소한 것은 뺀다.
     *
     * 저장공간이 꽉 차 어떻게 됐는지조차 적지 못하면 물러난다. 줄이 그대로라 이어 돌리면 끝없이 되풀이한다.
     * 그렇게 물러나거나 도중에 취소되면 돌리던 것이 돌고 있다고 적힌 채 남는다. 다음에 누가 돌리든 먼저 정리하게 한다.
     */
    suspend fun drain(onSettled: (recordingId: String, Settled) -> Unit = { _, _ -> }) = withContext(io) {
        // 메인 스레드에서 돌지 않는다. 녹음이 시작되면 화면을 그리느라 바빠 엔진을 놓는 일이 늦어진다.
        draining.withLock {
            var isDrained = false
            try {
                // 돌기 시작한 뒤에 정리하면 지금 돌리는 것까지 줄 선 것으로 바뀐다. 누가 깨웠든 먼저 한다.
                leftBehind.settle()
                while (true) {
                    val run = repository.next() ?: break
                    process(run)
                    settled(run)?.let { onSettled(run.recordingId, it) }
                }
                isDrained = true
            } catch (e: SQLException) {
                Log.w(TAG, "처리 상태를 적지 못해 멈춘다: ${e.withoutMessage()}")
            } finally {
                if (!isDrained) leftBehind.reopen()
            }
        }
    }

    private suspend fun settled(run: ProcessingRunEntity): Settled? =
        when (val status = repository.observeStatus(run.recordingId).first()) {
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

    private suspend fun process(run: ProcessingRunEntity) {
        runUntil({ awaitDropped(run.id) }) { attempt(run) }
        // 다음 단계가 같은 소리를 쓴다. 이 녹음에서 할 일이 더 없을 때만 지운다. 다시 만들 수 있다.
        if (repository.next()?.recordingId != run.recordingId) maker.discard(files.speech(run.recordingId))
    }

    /** 사용자가 멈추거나 녹음을 지울 때까지 기다린다. */
    private suspend fun awaitDropped(runId: Long) {
        repository.observeRun(runId).first { it == null || it.state == RunState.CANCELLED || it.state == RunState.SKIPPED }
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
            val isDiskFull = e is SQLException && e.isDiskFull
            // 다시 만들 수 있는 소리부터 지운다. 한 시간에 230MB 라, 실패했다고 적을 자리가 생긴다.
            if (isDiskFull) maker.discard(files.speech(run.recordingId))
            val failure = if (isDiskFull) EngineFailure.STORAGE_FULL else EngineFailure.INTERNAL
            repository.fail(run.id, EngineException(failure, e.javaClass.simpleName, e), now())
        }
    }

    /**
     * 한 단계를 끝까지 한다. 녹음이 시작되면 하던 계산을 그 자리에서 버리고, 녹음이 끝난 뒤 저장한 자리부터 다시 한다.
     *
     * 조각이 끝나기를 기다리지 않는다. 그동안 녹음과 CPU 를 나눠 쓰면 녹음이 소리를 놓칠 수 있다. 기다리는 동안에는
     * 엔진의 차례를 쥐지 않는다. 지금 녹음을 미리 처리하는 데([HeadStart]) 쓸 수 있다.
     */
    private suspend fun execute(run: ProcessingRunEntity) {
        findModel(run) ?: return skipSpeakersOutsideRecording(run)
        val planned = maker.plan(files.audio(run.recordingId), files.speech(run.recordingId))
        if (!repository.begin(run.id, planned, now())) return
        var isInterrupted = false
        do {
            rest(run.id, isInterrupted)
            isInterrupted = !runUntilRecording {
                turn.mutex.withLock {
                    // 차례를 얻은 뒤에 읽는다. 앞서 엔진을 쓰던 미리 하기가 마지막으로 저장한 것까지 보아야 거기서 잇는다.
                    // 녹음이 끼어들기 직전에 끝났거나 쉬는 사이에 멈췄으면 더 할 일이 없다.
                    repository.observeRun(run.id).first()?.takeIf { it.state == RunState.RUNNING }?.let { advance(it) }
                }
            }
        } while (isInterrupted)
    }

    /** 엔진은 쓰지 않지만 글 전체를 훑으므로 녹음에는 비켜 준다. 뜨겁거나 배터리가 모자라다고 다 받아 적은 글을 미루지는 않는다. */
    private suspend fun skipSpeakersOutsideRecording(run: ProcessingRunEntity) {
        do gate.blockedBy.first { it != PauseReason.RECORDING } while (!runUntilRecording { skipSpeakers(run) })
    }

    /** 녹음이 시작되면 [work] 를 버리고 false. */
    private suspend fun runUntilRecording(work: suspend () -> Unit): Boolean =
        runUntil({ gate.blockedBy.first { it == PauseReason.RECORDING } }, work)

    /** 화자 나누기 모델만 없으면 null. 다 받아 적은 글을 실패로 끝내지 않는다. 화자는 모델을 설치한 뒤에 따로 나눌 수 있다. */
    private suspend fun findModel(run: ProcessingRunEntity): VerifiedModel? {
        val model = models.find(run.stage.role)
        if (model == null && run.stage == RunStage.TRANSCRIBE) throw EngineException(EngineFailure.MODEL_MISSING, run.stage.role.name)
        return model
    }

    /** 저장한 자리부터 끝까지 간다. 녹음을 기다리는 몇 시간 사이에 모델을 지우거나 바꿨을 수 있어 다시 찾는다. */
    private suspend fun advance(run: ProcessingRunEntity) {
        val model = findModel(run) ?: return skipSpeakers(run)
        try {
            try {
                runStage(run, model, if (run.continuesWith(model)) repository.resumePoint(run) else startOver(run))
            } catch (_: StaleProgressException) {
                runStage(run, model, startOver(run))
            }
        } catch (e: EngineException) {
            if (e.failure == EngineFailure.MODEL_UNUSABLE) models.reportUnusable(run.stage.role, model)
            throw e
        }
    }

    private suspend fun startOver(run: ProcessingRunEntity): ResumePoint {
        if (run.processedSamples > 0) repository.reset(run.id, now())
        return ResumePoint(0)
    }

    private suspend fun runStage(run: ProcessingRunEntity, model: VerifiedModel, from: ResumePoint) {
        val audio = maker.make(
            files.audio(run.recordingId), files.speech(run.recordingId), from.nextSample,
            checkActive = currentCoroutineContext()::ensureActive,
        )
        stages.run(run, model, audio, from) { reached ->
            repository.reach(run.id, reached)
            rest(run.id)
        }
        when (run.stage) {
            RunStage.TRANSCRIBE ->
                if (repository.hasDiarization(run.recordingId)) repository.finishTranscription(run.id, now())
                else repository.finishDiarization(run, attribute(run), now())
            RunStage.DIARIZE -> repository.finishDiarization(run, attribute(run, repository.activity(run.id)), now())
        }
    }

    private suspend fun skipSpeakers(run: ProcessingRunEntity) = repository.skipDiarization(run, attribute(run), now())

    /** 단어마다 화자를 붙인다. [activity] 가 비었으면 모두 「모름」이 된다. */
    private suspend fun attribute(run: ProcessingRunEntity, activity: Flow<SpeakerActivity> = emptyFlow()): Attribution =
        attributor.attribute(repository.words(run.recordingId), activity)

    /**
     * 뜨겁거나 녹음하는 동안 여기서 기다린다. 배터리가 모자라면 기다리지 않고 물러난다.
     *
     * @param mayBePaused 쉬다가 끊긴 뒤다. 쉴 까닭이 그새 사라졌어도 쉰다고 적어 둔 것을 되돌린다.
     */
    private suspend fun rest(runId: Long, mayBePaused: Boolean = false) {
        var hasPaused = mayBePaused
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

/** [signal] 이 먼저 돌아오면 [work] 를 그 자리에서 버린다. [work] 를 끝까지 했으면 true. */
internal suspend fun runUntil(signal: suspend () -> Unit, work: suspend () -> Unit): Boolean = coroutineScope {
    val working = launch { work() }
    val watching = launch {
        signal()
        working.cancel()
    }
    working.join()
    watching.cancel()
    !working.isCancelled
}
