package app.malgyeol.core.database

import app.malgyeol.core.database.dao.PieceRows
import app.malgyeol.core.database.entity.EngineStateEntity
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.entity.SpeakerActivityEntity
import app.malgyeol.core.database.entity.TranscriptPieceEntity
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.entity.WordEntity
import app.malgyeol.core.database.entity.WordSpeakerEntity
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.RunState
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.database.model.WordTimeSource
import app.malgyeol.core.database.model.statusOf
import app.malgyeol.core.inference.Attribution
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineReport
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.RecognizedWord
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.SpeakerActivity
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.TranscriptPiece
import app.malgyeol.core.inference.VerifiedModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/**
 * 처리 대기열과 결과를 쌓는 창구.
 *
 * 취소도 여기에 적는 것으로 끝난다. 돌고 있는 쪽은 [observeRun] 을 보다가 스스로 멈춘다.
 */
@Singleton
class ProcessingRepository @Inject constructor(database: MalgyeolDatabase) {
    private val dao = database.processing()

    // ---- 화면 ----

    fun observeStatus(recordingId: String): Flow<ProcessingStatus> =
        dao.observe(recordingId).map(::statusOf).distinctUntilChanged()

    /** 전사를 청한 적이 있는 녹음만 들어 있다. */
    fun observeStatuses(): Flow<Map<String, ProcessingStatus>> =
        dao.observeAll().map { runs -> runs.groupBy { it.recordingId }.mapValues { statusOf(it.value) } }.distinctUntilChanged()

    /**
     * 처음부터 처리하도록 줄을 세운다. 앞서 만든 결과가 있으면 지운다.
     *
     * @param holdFor 있으면 줄에 세우지 않고 이 까닭으로 멈춰 둔다. [resume] 이 줄에 세운다.
     */
    suspend fun enqueue(recordingId: String, options: TranscriptOptions, now: Long, holdFor: PauseReason? = null) {
        val state = if (holdFor == null) RunState.QUEUED else RunState.PAUSED
        fun run(stage: RunStage) = ProcessingRunEntity(
            recordingId = recordingId, stage = stage, state = state, pauseReason = holdFor, createdAt = now, updatedAt = now,
        )
        dao.replaceRuns(
            recordingId,
            listOfNotNull(
                run(RunStage.TRANSCRIBE).copy(language = options.language, style = options.style),
                run(RunStage.DIARIZE).takeIf { options.hasSpeakers },
            ),
        )
    }

    /** 끝나지 않은 단계를 줄에서 빼 멈춰 둔다. 저장한 자리는 남는다. */
    suspend fun hold(recordingId: String, reason: PauseReason, now: Long) = dao.hold(recordingId, reason.name, now)

    /** [reason] 으로 멈춰 둔 녹음 가운데 가장 먼저 청한 것. */
    suspend fun nextHeld(reason: PauseReason): String? = dao.nextHeld(reason.name)

    /** 저장한 자리는 남는다. */
    suspend fun cancel(recordingId: String, now: Long) = dao.cancel(recordingId, now)

    /** 멈췄거나 실패했거나 취소한 것을 저장한 자리부터 잇는다. */
    suspend fun resume(recordingId: String, now: Long) = dao.requeue(recordingId, now)

    /**
     * 앞선 프로세스가 돌리다 만 것을 다시 줄 세운다. 이 프로세스가 아무것도 돌리지 않을 때만 부른다.
     *
     * 처리하다 앱이 죽기를 되풀이하는 녹음은 [MAX_IDLE_STARTS] 번까지만 저절로 잇는다.
     */
    suspend fun requeueLeftBehind(now: Long) = dao.requeueLeftBehind(MAX_IDLE_STARTS, now)

    /** 돌던 것을 모두 멈춰 둔다. 줄 선 것은 그대로다. */
    suspend fun pauseAll(reason: PauseReason, now: Long) = dao.pauseAll(reason.name, now)

    /** 앱이 앞에 나와 처리 시간이 다시 채워졌다. */
    suspend fun requeueTimeLimited(now: Long) = dao.requeueTimeLimited(now)

    // ---- 처리하는 쪽 ----

    suspend fun next(): ProcessingRunEntity? = dao.next()

    /** 녹음을 지우면 null 이 나온다. */
    fun observeRun(runId: Long): Flow<ProcessingRunEntity?> = dao.observeRun(runId)

    /** 그 사이 취소됐으면 false. */
    suspend fun begin(runId: Long, device: ComputeDevice, audio: SpeechAudio, now: Long): Boolean =
        dao.begin(runId, device, audio.totalSamples, now) > 0

    suspend fun setEngine(runId: Long, model: VerifiedModel, report: EngineReport, now: Long) = dao.setEngine(
        runId, model.id, model.revision, model.sha256,
        report.precision, report.runtime, report.settings, report.deviceName, now,
    )

    suspend fun resumePoint(run: ProcessingRunEntity) = ResumePoint(run.processedSamples, dao.engineState(run.id))

    /** [pieces] 와 이어 갈 자리는 함께 남거나 함께 없다. */
    suspend fun savePieces(runId: Long, pieces: List<TranscriptPiece>, nextSample: Long, now: Long) = dao.commitPieces(
        runId,
        pieces.map { piece ->
            PieceRows(
                TranscriptPieceEntity(
                    runId, ordinal = 0, beginSample = piece.beginSample, endSample = piece.endSample,
                    text = piece.text, isFailed = piece.isFailed,
                ),
                piece.words.map {
                    WordEntity(
                        runId, ordinal = 0, piece = 0, startMillis = it.startMillis, endMillis = it.endMillis,
                        text = it.text, timeSource = WordTimeSource.ALIGNER,
                    )
                },
            )
        },
        nextSample, now,
    )

    suspend fun saveActivity(runId: Long, activity: SpeakerActivity, resume: ResumePoint, now: Long) = dao.commitActivity(
        SpeakerActivityEntity(
            runId, activity.firstFrame, activity.frameMicros, activity.speakerCount, activity.probabilities.toBytes(),
        ),
        EngineStateEntity(runId, checkNotNull(resume.engineState) { "화자 분리는 상태 없이 이어 갈 수 없다" }),
        resume.nextSample, now,
    )

    suspend fun reset(runId: Long, now: Long) = dao.reset(runId, now)

    suspend fun pause(runId: Long, reason: PauseReason, now: Long) =
        dao.setState(runId, RunState.PAUSED.name, reason.name, null, null, now)

    /** 잠깐 멈췄던 것을 다시 돌린다. */
    suspend fun unpause(runId: Long, now: Long) = dao.setState(runId, RunState.RUNNING.name, null, null, null, now)

    suspend fun fail(runId: Long, cause: EngineException, now: Long) =
        dao.setState(runId, RunState.FAILED.name, null, cause.failure.name, cause.detail, now)

    suspend fun finishTranscription(runId: Long, placement: Placement, now: Long) =
        dao.finish(runId, placement.device, placement.acceleratorShare, now)

    /** 이 녹음의 화자도 나누기로 했는지. */
    suspend fun hasDiarization(recordingId: String): Boolean = dao.run(recordingId, RunStage.DIARIZE) != null

    /** 전사 단계가 낸 단어. 순서가 [Attribution] 의 순서다. */
    suspend fun words(recordingId: String): List<RecognizedWord> =
        dao.words(transcription(recordingId)).map { RecognizedWord(it.text, it.startMillis, it.endMillis) }

    fun activity(runId: Long): Flow<SpeakerActivity> = flow {
        var after = -1L
        while (true) {
            val row = dao.activityAfter(runId, after) ?: break
            emit(SpeakerActivity(row.firstFrame, row.frameMicros, row.speakerCount, row.probabilities.toFloats()))
            after = row.firstFrame
        }
    }

    /** 단어마다 정한 화자와 발화를 저장하고 마지막 단계인 [run] 을 끝맺는다. 한 트랜잭션이다. */
    suspend fun finishDiarization(run: ProcessingRunEntity, placement: Placement, attribution: Attribution, now: Long) {
        val transcription = transcription(run.recordingId)
        val untimed = dao.untimedPieces(transcription)
        val slots = attribution.words.flatMap { listOfNotNull(it.slot, it.otherSlot) }.distinct().sorted()
        dao.finishWithSpeakers(run.id, placement.device, placement.acceleratorShare, slots, now) { ids ->
            val words = attribution.words.mapIndexed { i, word ->
                WordSpeakerEntity(
                    transcription, i, word.slot?.let(ids::getValue), word.confidence,
                    word.isUncertain, word.isOverlapped, word.otherSlot?.let(ids::getValue),
                )
            }
            val utterances = attribution.utterances.map {
                UtteranceEntity(
                    runId = transcription, firstWord = it.firstWord, lastWord = it.firstWord + it.wordCount - 1, piece = null,
                    startMillis = it.startMillis, endMillis = it.endMillis, speakerId = it.slot?.let(ids::getValue),
                )
            }
            // 시각을 모르는 글은 누가 말했는지도 알 수 없다. 버리지 않고 화자 없이 남긴다. 전사하지 못한 구간도 자리를 남긴다.
            val texts = untimed.map {
                UtteranceEntity(
                    runId = transcription, firstWord = null, lastWord = null, piece = it.ordinal,
                    startMillis = SpeechAudio.samplesToMillis(it.beginSample),
                    endMillis = SpeechAudio.samplesToMillis(it.endSample), speakerId = null,
                )
            }
            words to utterances + texts
        }
    }

    private suspend fun transcription(recordingId: String): Long =
        checkNotNull(dao.run(recordingId, RunStage.TRANSCRIBE)) { "전사 단계가 없다" }.id

    private companion object {
        const val MAX_IDLE_STARTS = 3
    }
}

private fun FloatArray.toBytes(): ByteArray =
    ByteArray(size * Float.SIZE_BYTES).also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().put(this) }

private fun ByteArray.toFloats(): FloatArray =
    FloatArray(size / Float.SIZE_BYTES).also { ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
