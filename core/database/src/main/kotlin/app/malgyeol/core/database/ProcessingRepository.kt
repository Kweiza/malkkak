package app.malgyeol.core.database

import app.malgyeol.core.database.dao.PieceRows
import app.malgyeol.core.database.entity.EngineStateEntity
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.entity.RunWordsEntity
import app.malgyeol.core.database.entity.SpeakerActivityEntity
import app.malgyeol.core.database.entity.TranscriptPieceEntity
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.entity.WordChangeEntity
import app.malgyeol.core.database.entity.WordEntity
import app.malgyeol.core.database.entity.WordSpeakerEntity
import app.malgyeol.core.database.entity.toText
import app.malgyeol.core.database.model.MadeWith
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.Reached
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.RunState
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.database.model.WordTimeSource
import app.malgyeol.core.database.model.madeWithOf
import app.malgyeol.core.database.model.statusOf
import app.malgyeol.core.inference.Attribution
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.ListedWord
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.RecognizedWord
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.SpeakerActivity
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.TranscriptPiece
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.toLines
import app.malgyeol.core.inference.toListedWords
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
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

    /** 지금 도는 단계가 푼 자리. 앱이 죽으면 저장하지 못한 조각은 다시 풀므로 디스크에는 적지 않는다. */
    private val reached = MutableStateFlow<Reached?>(null)

    // ---- 화면 ----

    fun observeStatus(recordingId: String): Flow<ProcessingStatus> =
        combine(dao.observe(recordingId), reached, ::statusOf).distinctUntilChanged()

    /** 전사를 청한 적이 있는 녹음만 들어 있다. */
    fun observeStatuses(): Flow<Map<String, ProcessingStatus>> =
        combine(dao.observeAll(), reached) { runs, reached -> runs.groupBy { it.recordingId }.mapValues { statusOf(it.value, reached) } }
            .distinctUntilChanged()

    /** 무엇으로 처리했나. 아직 아무것도 만들지 않은 단계는 없다. */
    fun observeMadeWith(recordingId: String): Flow<List<MadeWith>> =
        combine(dao.observe(recordingId), dao.observeDevices(recordingId)) { runs, devices ->
            runs.mapNotNull { madeWithOf(it, devices) }
        }.distinctUntilChanged()

    /**
     * 처음부터 처리하도록 줄을 세운다. 앞서 만든 결과가 있으면 지운다.
     *
     * @param holdFor 있으면 줄에 세우지 않고 이 까닭으로 멈춰 둔다. [resume] 이 줄에 세운다.
     */
    suspend fun enqueue(recordingId: String, options: TranscriptOptions, now: Long, holdFor: PauseReason? = null) =
        dao.replaceRuns(recordingId, runsFor(recordingId, options, now, holdFor))

    /**
     * 녹음하는 동안 미리 할 것을 [PauseReason.HEAD_START] 로 둔다. 녹음이 끝났으면 아무것도 하지 않는다.
     *
     * 그 까닭만 빼면 [enqueue] 가 세우는 것과 똑같다. 저장하고 잇는 길도 같다.
     */
    suspend fun startWhileRecording(recordingId: String, options: TranscriptOptions, now: Long) =
        dao.replaceRunsWhileRecording(recordingId, runsFor(recordingId, options, now, PauseReason.HEAD_START))

    /**
     * 녹음은 끝났는데 어떻게 할지 아직 정하지 못한 녹음. 먼저 한 것이 앞에 온다.
     *
     * 미리 하던 것을 이을지 정하기 전에 앱이 죽었거나([PauseReason.HEAD_START]), 전사 모델을 기다린다([PauseReason.MODEL]).
     */
    suspend fun undecided(): List<String> = dao.undecided()

    private fun runsFor(recordingId: String, options: TranscriptOptions, now: Long, holdFor: PauseReason?): List<ProcessingRunEntity> {
        val state = if (holdFor == null) RunState.QUEUED else RunState.PAUSED
        fun run(stage: RunStage) = ProcessingRunEntity(
            recordingId = recordingId, stage = stage, state = state, pauseReason = holdFor, createdAt = now, updatedAt = now,
        )
        return listOfNotNull(
            run(RunStage.TRANSCRIBE).copy(
                language = options.language, style = options.style, usesWords = options.usesWords, rehearsMissed = options.rehearsMissed,
            ),
            run(RunStage.DIARIZE).takeIf { options.hasSpeakers },
        )
    }

    /** 줄을 세울 때 고른 것. [runsFor] 가 적은 것을 되읽는다. 세운 적이 없으면 null. */
    suspend fun options(recordingId: String): TranscriptOptions? = run(recordingId, RunStage.TRANSCRIBE)?.let {
        TranscriptOptions(it.language, checkNotNull(it.style), hasDiarization(recordingId), it.usesWords, it.rehearsMissed)
    }

    /** [stage] 의 줄. 세운 적이 없으면 null. */
    suspend fun run(recordingId: String, stage: RunStage): ProcessingRunEntity? = dao.run(recordingId, stage)

    /** 끝나지 않은 단계를 줄에서 빼 멈춰 둔다. 저장한 자리는 남는다. */
    suspend fun hold(recordingId: String, reason: PauseReason, now: Long) = dao.hold(recordingId, reason.name, now)

    /** [reason] 으로 멈춰 둔 녹음 가운데 가장 먼저 청한 것. */
    suspend fun nextHeld(reason: PauseReason): String? = dao.nextHeld(reason.name)

    /** 저장한 자리는 남는다. 화자만 나누던 것이면 글만 있는 상태로, 모델을 기다리기만 했으면 청하지 않은 때로 돌아간다. */
    suspend fun cancel(recordingId: String, now: Long) = dao.cancel(recordingId, now)

    /** 멈췄거나 실패했거나 취소한 것을 저장한 자리부터 잇는다. */
    suspend fun resume(recordingId: String, now: Long) = dao.requeue(recordingId, now)

    /**
     * 건너뛰었거나 하다 만 화자 나누기를 줄에 세운다. 다 나눴거나 나누지 않기로 한 녹음이면 아무것도 하지 않는다.
     *
     * 화자를 나누면 발화가 새로 갈리므로, 다 나눈 순간에 지금 발화와 거기에 고친 것이 지워진다.
     */
    suspend fun requeueDiarization(recordingId: String, now: Long) = dao.requeueDiarization(recordingId, now)

    /**
     * 앞선 프로세스가 돌리다 만 것을 다시 줄 세운다. 이 프로세스가 아무것도 돌리지 않을 때만 부른다.
     *
     * 처리하다 앱이 죽기를 되풀이하는 녹음은 [MAX_IDLE_STARTS] 번까지만 저절로 잇는다.
     */
    suspend fun requeueLeftBehind(now: Long) = dao.requeueLeftBehind(MAX_IDLE_STARTS, now)

    /** 이 프로세스가 돌리다 멈춘 것을 다시 줄 세운다. 앱이 죽은 것이 아니라 몇 번이든 잇는다. 아무것도 돌리지 않을 때만 부른다. */
    suspend fun requeueStopped(now: Long) = dao.requeueStopped(now)

    /** 돌던 것을 모두 멈춰 둔다. 줄 선 것은 그대로다. */
    suspend fun pauseAll(reason: PauseReason, now: Long) = dao.pauseAll(reason.name, now)

    /** 앱이 앞에 나와 처리 시간이 다시 채워졌다. */
    suspend fun requeueTimeLimited(now: Long) = dao.requeueTimeLimited(now)

    // ---- 처리하는 쪽 ----

    suspend fun next(): ProcessingRunEntity? = dao.next()

    /** 녹음을 지우면 null 이 나온다. */
    fun observeRun(runId: Long): Flow<ProcessingRunEntity?> = dao.observeRun(runId)

    /** 그 사이 취소됐으면 false. */
    suspend fun begin(runId: Long, audio: SpeechAudio, now: Long): Boolean {
        reached.value = null
        return dao.begin(runId, audio.totalSamples, now) > 0
    }

    /** 엔진이 [sample] 까지 풀었다. 진행률에만 쓴다. 이어 할 자리는 저장한 조각이 정한다. */
    fun reach(runId: Long, sample: Long) {
        reached.value = Reached(runId, sample)
    }

    suspend fun setEngine(runId: Long, model: VerifiedModel, opened: EngineEvent.Started, now: Long) {
        val report = opened.report
        dao.setEngine(
            runId, model.id, model.revision, model.sha256,
            report.precision, report.runtime, report.settings, report.deviceName, now,
        )
        opened.npuEncoder?.let { dao.setNpuModel(runId, it.id, it.revision, it.sha256, now) }
    }

    /** NPU 가 실패해 CPU 로 잇는다. 이어서 몇 번이나 실패했는지는 [ProcessingRunEntity.npuFailures] 에 있다. */
    suspend fun addNpuFailure(runId: Long, now: Long) = dao.addNpuFailure(runId, now)

    suspend fun resumePoint(run: ProcessingRunEntity) = ResumePoint(run.processedSamples, dao.engineState(run.id))

    /** 이 단계를 시작할 때의 단어장. 이어서 할 때 다시 읽는다. */
    suspend fun saveWords(runId: Long, words: List<ListedWord>) =
        if (words.isEmpty()) dao.deleteRunWords(runId) else dao.saveRunWords(RunWordsEntity(runId, words.toLines()))

    /** [saveWords] 로 적어 둔 것. */
    suspend fun savedWords(runId: Long): List<ListedWord> = dao.runWords(runId).orEmpty().toListedWords()

    /** [pieces] 와 이어 갈 자리, 그것을 계산한 자리는 함께 남거나 함께 없다. */
    suspend fun savePieces(
        runId: Long,
        pieces: List<TranscriptPiece>,
        nextSample: Long,
        placement: Placement,
        now: Long,
    ) = dao.commitPieces(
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
                        text = it.text, timeSource = WordTimeSource.ALIGNER, isRecovered = it.isRecovered,
                    )
                },
                piece.changes.map {
                    WordChangeEntity(
                        runId, ordinal = 0, piece = 0, textStart = it.start, textEnd = it.end,
                        firstWord = it.firstWord, lastWord = it.firstWord?.let { first -> first + it.wordCount - 1 },
                        word = it.word, original = it.original, scoreGap = it.scoreGap,
                    )
                },
            )
        },
        nextSample, placement, now,
    )

    suspend fun saveActivity(
        runId: Long,
        activity: SpeakerActivity,
        resume: ResumePoint,
        placement: Placement,
        now: Long,
    ) = dao.commitActivity(
        SpeakerActivityEntity(
            runId, activity.firstFrame, activity.frameMicros, activity.speakerCount, activity.probabilities.toBytes(),
        ),
        EngineStateEntity(runId, checkNotNull(resume.engineState) { "화자 분리는 상태 없이 이어 갈 수 없다" }),
        resume.nextSample, placement, now,
    )

    suspend fun reset(runId: Long, now: Long) = dao.reset(runId, now)

    suspend fun pause(runId: Long, reason: PauseReason, now: Long) =
        dao.setState(runId, RunState.PAUSED.name, reason.name, null, null, now)

    /** 잠깐 멈췄던 것을 다시 돌린다. */
    suspend fun unpause(runId: Long, now: Long) = dao.setState(runId, RunState.RUNNING.name, null, null, null, now)

    suspend fun fail(runId: Long, cause: EngineException, now: Long) =
        dao.setState(runId, RunState.FAILED.name, null, cause.failure.name, cause.detail, now)

    suspend fun finishTranscription(runId: Long, now: Long) = dao.finish(runId, now)

    /** 이 녹음의 화자도 나누기로 했는지. */
    suspend fun hasDiarization(recordingId: String): Boolean = run(recordingId, RunStage.DIARIZE) != null

    /** 전사 단계가 낸 단어. 순서가 [Attribution] 의 순서다. */
    suspend fun words(recordingId: String): List<RecognizedWord> =
        dao.words(transcription(recordingId)).map { RecognizedWord(it.text, it.startMillis, it.endMillis, it.isRecovered) }

    fun activity(runId: Long): Flow<SpeakerActivity> = flow {
        var after = -1L
        while (true) {
            val row = dao.activityAfter(runId, after) ?: break
            emit(SpeakerActivity(row.firstFrame, row.frameMicros, row.speakerCount, row.probabilities.toFloats()))
            after = row.firstFrame
        }
    }

    /** 단어마다 정한 화자와 발화를 저장하고 마지막 단계인 [run] 을 끝맺는다. 한 트랜잭션이다. */
    suspend fun finishDiarization(run: ProcessingRunEntity, attribution: Attribution, now: Long) =
        saveUtterances(run, attribution) { dao.finish(run.id, now) }

    /**
     * 화자 나누기인 [run] 을 하지 않고 넘어간다. 글은 화자 없이도 읽고 고칠 수 있게 발화로 남긴다.
     *
     * 앞서 건너뛰며 만든 발화가 있으면 사람이 고쳤을 수 있으니 그대로 둔다.
     */
    suspend fun skipDiarization(run: ProcessingRunEntity, attribution: Attribution, now: Long) {
        if (dao.hasUtterances(transcription(run.recordingId))) dao.markSkipped(run.id, now)
        else saveUtterances(run, attribution) { dao.markSkipped(run.id, now) }
    }

    private suspend fun saveUtterances(run: ProcessingRunEntity, attribution: Attribution, finish: suspend () -> Unit) {
        val transcription = transcription(run.recordingId)
        val said = dao.words(transcription)
        val untimed = dao.untimedPieces(transcription)
        val slots = attribution.words.flatMap { listOfNotNull(it.slot, it.otherSlot) }.distinct().sorted()
        fun rows(ids: Map<Int, Long>): Pair<List<WordSpeakerEntity>, List<UtteranceEntity>> {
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
                    originalText = said.subList(it.firstWord, it.firstWord + it.wordCount).toText(),
                )
            }
            // 시각을 모르는 글은 누가 말했는지도 알 수 없다. 버리지 않고 화자 없이 남긴다. 전사하지 못한 구간도 자리를 남긴다.
            val texts = untimed.map {
                UtteranceEntity(
                    runId = transcription, firstWord = null, lastWord = null, piece = it.ordinal,
                    startMillis = SpeechAudio.samplesToMillis(it.beginSample),
                    endMillis = SpeechAudio.samplesToMillis(it.endSample), speakerId = null, originalText = it.text.trim(),
                )
            }
            return words to utterances + texts
        }
        dao.finishWithUtterances(run.id, transcription, slots, ::rows, finish)
    }

    private suspend fun transcription(recordingId: String): Long =
        checkNotNull(run(recordingId, RunStage.TRANSCRIBE)) { "전사 단계가 없다" }.id

    private companion object {
        const val MAX_IDLE_STARTS = 3
    }
}

private fun FloatArray.toBytes(): ByteArray =
    ByteArray(size * Float.SIZE_BYTES).also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().put(this) }

private fun ByteArray.toFloats(): FloatArray =
    FloatArray(size / Float.SIZE_BYTES).also { ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
