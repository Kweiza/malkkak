package app.malgyeol.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import app.malgyeol.core.database.entity.EngineStateEntity
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.entity.RunWordsEntity
import app.malgyeol.core.database.entity.SpeakerActivityEntity
import app.malgyeol.core.database.entity.SpeakerEntity
import app.malgyeol.core.database.entity.TranscriptPieceEntity
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.entity.WordChangeEntity
import app.malgyeol.core.database.entity.WordEntity
import app.malgyeol.core.database.entity.WordSpeakerEntity
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.joined
import kotlinx.coroutines.flow.Flow

/** 받아 적은 구간 하나와 그 단어, 바꿔 적은 자리. 순번은 구간 안에서의 것이다. */
internal data class PieceRows(val piece: TranscriptPieceEntity, val words: List<WordEntity>, val changes: List<WordChangeEntity>)

internal data class DeviceSamples(val device: ComputeDevice?, val samples: Long)

/** 처리기가 쥐고 있다. 돌고 있거나, 뜨겁거나 녹음 중이라 쉰다. */
private const val AT_WORK = "state = 'RUNNING' OR (state = 'PAUSED' AND pause_reason IN ('HEAT', 'RECORDING'))"

/**
 * 처리 대기열과, 처리하면서 쌓는 결과.
 *
 * 결과와 「어디까지 했나」는 늘 한 트랜잭션에 들어간다. 앱이 언제 죽어도 둘이 어긋나지 않는다.
 * 단어와 바꿔 적은 자리, 확률을 고치는 함수는 두지 않는다. 지우는 길은 단계나 녹음을 통째로 지우는 것뿐이다.
 */
@Dao
internal interface ProcessingDao {
    // ---- 대기열 ----

    @Query("SELECT * FROM processing_runs ORDER BY id")
    fun observeAll(): Flow<List<ProcessingRunEntity>>

    @Query("SELECT * FROM processing_runs WHERE recording_id = :recordingId ORDER BY id")
    fun observe(recordingId: String): Flow<List<ProcessingRunEntity>>

    @Query("SELECT * FROM processing_runs WHERE id = :runId")
    fun observeRun(runId: Long): Flow<ProcessingRunEntity?>

    @Query("SELECT * FROM processing_runs WHERE id = :runId")
    suspend fun run(runId: Long): ProcessingRunEntity?

    @Query("SELECT * FROM processing_runs WHERE recording_id = :recordingId AND stage = :stage")
    suspend fun run(recordingId: String, stage: RunStage): ProcessingRunEntity?

    /** 앞 단계가 끝나지 않은 단계는 차례가 오지 않는다. */
    @Query(
        """
        SELECT * FROM processing_runs AS run WHERE state = 'QUEUED' AND NOT EXISTS (
            SELECT 1 FROM processing_runs AS earlier
            WHERE earlier.recording_id = run.recording_id AND earlier.id < run.id AND earlier.state != 'DONE'
        ) ORDER BY id LIMIT 1
        """,
    )
    suspend fun next(): ProcessingRunEntity?

    // 휴지통에 든 녹음은 줄에 세우지 않는다. 넣을 때 하던 것을 멈췄으니([cancel]) 새로 세우는 세 길만 막으면 된다.

    /** 앞서 만든 결과까지 지우고 처음부터 다시 줄을 세운다. */
    @Transaction
    suspend fun replaceRuns(recordingId: String, runs: List<ProcessingRunEntity>) {
        if (!isKept(recordingId)) return
        deleteRuns(recordingId)
        runs.forEach { insertRun(it) }
    }

    /** 녹음하는 동안에만 [replaceRuns] 를 한다. 끝난 뒤에 줄을 세우는 것과 엇갈려도 그것을 덮지 않는다. */
    @Transaction
    suspend fun replaceRunsWhileRecording(recordingId: String, runs: List<ProcessingRunEntity>) {
        if (isRecording(recordingId)) replaceRuns(recordingId, runs)
    }

    @Query("SELECT EXISTS (SELECT 1 FROM recordings WHERE id = :recordingId AND trashed_at IS NULL)")
    suspend fun isKept(recordingId: String): Boolean

    @Query("SELECT EXISTS (SELECT 1 FROM recordings WHERE id = :recordingId AND state = 'RECORDING')")
    suspend fun isRecording(recordingId: String): Boolean

    @Query("DELETE FROM processing_runs WHERE recording_id = :recordingId")
    suspend fun deleteRuns(recordingId: String)

    @Insert
    suspend fun insertRun(run: ProcessingRunEntity): Long

    @Transaction
    suspend fun cancel(recordingId: String, now: Long) {
        deleteWaitingForModel(recordingId)
        stop(recordingId, now)
    }

    /** 모델을 기다리기만 한 것은 멈출 것도 이을 것도 없다. 청하지 않은 때로 돌린다. */
    @Query(
        """
        DELETE FROM processing_runs WHERE recording_id = :recordingId AND NOT EXISTS (
            SELECT 1 FROM processing_runs AS run
            WHERE run.recording_id = :recordingId AND (run.pause_reason IS NOT 'MODEL' OR run.processed_samples > 0)
        )
        """,
    )
    suspend fun deleteWaitingForModel(recordingId: String)

    /** 화자 없이 다 만든 글이 있는데 화자만 나누던 것이면, 그 글이 끝난 것으로 남도록 하기 전으로 돌린다. */
    @Query(
        """
        UPDATE processing_runs SET pause_reason = NULL, updated_at = :now, state = CASE WHEN EXISTS (
                SELECT 1 FROM utterances JOIN processing_runs AS heard ON heard.id = utterances.run_id
                WHERE heard.recording_id = :recordingId
            ) THEN 'SKIPPED' ELSE 'CANCELLED' END
        WHERE recording_id = :recordingId AND state IN ('QUEUED', 'RUNNING', 'PAUSED')
        """,
    )
    suspend fun stop(recordingId: String, now: Long)

    @Query(
        """
        UPDATE processing_runs
        SET state = 'QUEUED', pause_reason = NULL, error_code = NULL, error_detail = NULL, idle_starts = 0, updated_at = :now
        WHERE recording_id = :recordingId AND state IN ('PAUSED', 'FAILED', 'CANCELLED')
            AND EXISTS (SELECT 1 FROM recordings WHERE id = :recordingId AND trashed_at IS NULL)
        """,
    )
    suspend fun requeue(recordingId: String, now: Long)

    /** 건너뛴 화자 나누기까지 줄에 세운다. */
    @Query(
        """
        UPDATE processing_runs
        SET state = 'QUEUED', pause_reason = NULL, error_code = NULL, error_detail = NULL, idle_starts = 0, updated_at = :now
        WHERE recording_id = :recordingId AND stage = 'DIARIZE' AND state IN ('SKIPPED', 'PAUSED', 'FAILED', 'CANCELLED')
            AND EXISTS (SELECT 1 FROM recordings WHERE id = :recordingId AND trashed_at IS NULL)
        """,
    )
    suspend fun requeueDiarization(recordingId: String, now: Long)

    /** 헛돈 횟수가 [maxIdleStarts] 에 이른 것은 줄을 세우지 않고 멈춰 둔다. 충전기나 모델이나 녹음의 끝을 기다리는 것은 돌리다 만 것이 아니다. */
    @Query(
        """
        UPDATE processing_runs SET
            state = CASE WHEN idle_starts < :maxIdleStarts THEN 'QUEUED' ELSE 'PAUSED' END,
            pause_reason = CASE WHEN idle_starts < :maxIdleStarts THEN NULL ELSE 'INTERRUPTED' END,
            updated_at = :now
        WHERE state IN ('RUNNING', 'PAUSED') AND (pause_reason IS NULL OR pause_reason NOT IN ('CHARGER', 'MODEL', 'HEAD_START'))
        """,
    )
    suspend fun requeueLeftBehind(maxIdleStarts: Int, now: Long)

    /** 누가 돌리고 있는 것만 멈춘다. 사용자나 충전기를 기다리는 것은 그대로다. */
    @Query(
        """
        UPDATE processing_runs SET state = 'PAUSED', pause_reason = :reason, updated_at = :now
        WHERE $AT_WORK
        """,
    )
    suspend fun pauseAll(reason: String, now: Long)

    /** 멈추라고 해서 멈춘 것이라 [begin] 이 세어 둔 헛돈 횟수를 무른다. */
    @Query(
        """
        UPDATE processing_runs SET state = 'QUEUED', pause_reason = NULL, idle_starts = MAX(idle_starts - 1, 0), updated_at = :now
        WHERE $AT_WORK
        """,
    )
    suspend fun requeueStopped(now: Long)

    @Query(
        """
        UPDATE processing_runs SET state = 'PAUSED', pause_reason = :reason, updated_at = :now
        WHERE recording_id = :recordingId AND state IN ('QUEUED', 'RUNNING', 'PAUSED')
        """,
    )
    suspend fun hold(recordingId: String, reason: String, now: Long)

    @Query(
        """
        SELECT recording_id FROM processing_runs WHERE state = 'PAUSED' AND pause_reason IN ('HEAD_START', 'MODEL')
            AND EXISTS (SELECT 1 FROM recordings WHERE recordings.id = recording_id AND state != 'RECORDING')
        GROUP BY recording_id ORDER BY MIN(id)
        """,
    )
    suspend fun undecided(): List<String>

    @Query("SELECT recording_id FROM processing_runs WHERE state = 'PAUSED' AND pause_reason = :reason ORDER BY id LIMIT 1")
    suspend fun nextHeld(reason: String): String?

    @Query(
        """
        UPDATE processing_runs
        SET state = 'QUEUED', pause_reason = NULL, updated_at = :now WHERE pause_reason = 'TIME_LIMIT'
        """,
    )
    suspend fun requeueTimeLimited(now: Long)

    // ---- 한 단계를 도는 동안. 그 사이 취소되거나 지워졌으면 0 을 돌려주고 아무것도 바꾸지 않는다 ----

    @Query(
        """
        UPDATE processing_runs SET state = 'RUNNING', pause_reason = NULL, error_code = NULL, error_detail = NULL,
            total_samples = :totalSamples, idle_starts = idle_starts + 1, updated_at = :now
        WHERE id = :runId AND state = 'QUEUED'
        """,
    )
    suspend fun begin(runId: Long, totalSamples: Long, now: Long): Int

    @Query(
        """
        UPDATE processing_runs SET engine_model_id = :modelId, engine_model_revision = :modelRevision,
            engine_model_sha256 = :modelSha256, engine_precision = :precision, engine_runtime = :runtime,
            engine_settings = :settings, engine_device_name = :deviceName, updated_at = :now
        WHERE id = :runId
        """,
    )
    suspend fun setEngine(
        runId: Long,
        modelId: String,
        modelRevision: String,
        modelSha256: String,
        precision: String,
        runtime: String,
        settings: String,
        deviceName: String,
        now: Long,
    )

    @Query(
        """
        UPDATE processing_runs SET npu_model_id = :id, npu_model_revision = :revision, npu_model_sha256 = :sha256, updated_at = :now
        WHERE id = :runId
        """,
    )
    suspend fun setNpuModel(runId: Long, id: String, revision: String, sha256: String, now: Long)

    @Query("UPDATE processing_runs SET npu_failures = npu_failures + 1, updated_at = :now WHERE id = :runId")
    suspend fun addNpuFailure(runId: Long, now: Long)

    /** 살아 있는 단계([RunState.RUNNING][app.malgyeol.core.database.model.RunState.RUNNING], PAUSED)의 상태만 바꾼다. */
    @Query(
        """
        UPDATE processing_runs SET state = :state, pause_reason = :pauseReason, error_code = :errorCode,
            error_detail = :errorDetail, updated_at = :now
        WHERE id = :runId AND state IN ('QUEUED', 'RUNNING', 'PAUSED')
        """,
    )
    suspend fun setState(
        runId: Long,
        state: String,
        pauseReason: String?,
        errorCode: String?,
        errorDetail: String?,
        now: Long,
    ): Int

    /** 전사 전체에서의 순번은 여기서 정한다. */
    @Transaction
    suspend fun commitPieces(runId: Long, pieces: List<PieceRows>, nextSample: Long, placement: Placement, now: Long) {
        for ((piece, words, changes) in pieces) {
            val ordinal = pieceCount(runId)
            val firstWord = wordCount(runId)
            val firstChange = changeCount(runId)
            insertPiece(piece.copy(ordinal = ordinal, device = placement.device, acceleratorShare = placement.acceleratorShare))
            insertWords(words.mapIndexed { i, word -> word.copy(ordinal = firstWord + i, piece = ordinal) })
            insertChanges(
                changes.mapIndexed { i, change ->
                    change.copy(
                        ordinal = firstChange + i, piece = ordinal,
                        firstWord = change.firstWord?.plus(firstWord), lastWord = change.lastWord?.plus(firstWord),
                    )
                },
            )
        }
        advance(runId, nextSample, placement, now)
    }

    @Transaction
    suspend fun commitActivity(
        activity: SpeakerActivityEntity,
        state: EngineStateEntity,
        nextSample: Long,
        placement: Placement,
        now: Long,
    ) {
        insertActivity(activity)
        saveEngineState(state)
        advance(activity.runId, nextSample, placement, now)
    }

    /** [nextSample] 앞까지 저장했다. 방금 저장한 조각을 계산한 자리를 앞 조각들의 것에 합친다. */
    private suspend fun advance(runId: Long, nextSample: Long, placement: Placement, now: Long) {
        val run = run(runId) ?: return
        val before = run.usedDevice?.let { Placement(it, run.acceleratorShare) }
        val whole = before.joined(run.processedSamples, placement, nextSample - run.processedSamples)
        val npuFailures = if (placement.device == ComputeDevice.NPU) 0 else run.npuFailures
        setProgress(runId, nextSample, whole.device, whole.acceleratorShare, npuFailures, now)
    }

    /** 이 단계의 결과를 모두 지우고 처음으로 돌린다. */
    @Transaction
    suspend fun reset(runId: Long, now: Long) {
        deletePieces(runId)
        deleteActivity(runId)
        deleteEngineState(runId)
        deleteRunWords(runId)
        clearProgress(runId, now)
    }

    @Transaction
    suspend fun finish(runId: Long, now: Long) {
        deleteEngineState(runId)
        deleteRunWords(runId)
        markDone(runId, now)
    }

    /**
     * 화자와 발화를 넣고 [finish] 로 [runId] 를 끝맺는다.
     *
     * 화자 없이 먼저 만들어 둔 발화가 있으면 거기에 고친 것과 함께 여기서야 지운다. 화자를 나누다 그만두거나 실패해도
     * 읽고 고치던 글은 그대로 있다.
     */
    @Transaction
    suspend fun finishWithUtterances(
        runId: Long,
        transcriptionId: Long,
        slots: List<Int>,
        rows: (speakerIds: Map<Int, Long>) -> Pair<List<WordSpeakerEntity>, List<UtteranceEntity>>,
        finish: suspend () -> Unit,
    ) {
        deleteEdits(transcriptionId)
        deleteUtterances(transcriptionId)
        deleteWordSpeakers(transcriptionId)
        deleteSpeakers(runId)
        val ids = insertSpeakers(slots.map { SpeakerEntity(runId = runId, slot = it) })
        val (wordSpeakers, utterances) = rows(slots.zip(ids).toMap())
        insertWordSpeakers(wordSpeakers)
        insertUtterances(utterances)
        finish()
    }

    /** 전사의 구간이 바뀔 때마다 나온다. 장치마다 받아 적은 소리의 길이. */
    @Query(
        """
        SELECT device, SUM(end_sample - begin_sample) AS samples FROM transcript_pieces
        WHERE run_id IN (SELECT id FROM processing_runs WHERE recording_id = :recordingId) GROUP BY device
        """,
    )
    fun observeDevices(recordingId: String): Flow<List<DeviceSamples>>

    // ---- 이어서 하거나 다음 단계가 읽을 것 ----

    @Query("SELECT state FROM engine_states WHERE run_id = :runId")
    suspend fun engineState(runId: Long): ByteArray?

    @Query("SELECT words FROM run_words WHERE run_id = :runId")
    suspend fun runWords(runId: Long): String?

    @Query("SELECT * FROM words WHERE run_id = :runId ORDER BY ordinal")
    suspend fun words(runId: Long): List<WordEntity>

    /** 글이 있는데 시각을 모르는 구간과, 전사하지 못한 구간. */
    @Query(
        """
        SELECT * FROM transcript_pieces AS piece WHERE run_id = :runId AND (text != '' OR is_failed) AND NOT EXISTS (
            SELECT 1 FROM words WHERE words.run_id = piece.run_id AND words.piece = piece.ordinal
        ) ORDER BY ordinal
        """,
    )
    suspend fun untimedPieces(runId: Long): List<TranscriptPieceEntity>

    /** 한 번에 하나만 읽는다. 한 시간이면 모두 합해 약 11.5MB 다. */
    @Query("SELECT * FROM speaker_activity WHERE run_id = :runId AND first_frame > :after ORDER BY first_frame LIMIT 1")
    suspend fun activityAfter(runId: Long, after: Long): SpeakerActivityEntity?

    @Query("SELECT EXISTS (SELECT 1 FROM utterances WHERE run_id = :runId)")
    suspend fun hasUtterances(runId: Long): Boolean

    @Query("UPDATE processing_runs SET state = 'SKIPPED', pause_reason = NULL, updated_at = :now WHERE id = :runId")
    suspend fun markSkipped(runId: Long, now: Long)

    // ---- 위의 묶음 안에서만 쓰는 조각 ----

    @Query("SELECT COUNT(*) FROM transcript_pieces WHERE run_id = :runId")
    suspend fun pieceCount(runId: Long): Int

    @Query("SELECT COUNT(*) FROM words WHERE run_id = :runId")
    suspend fun wordCount(runId: Long): Int

    @Query("SELECT COUNT(*) FROM word_changes WHERE run_id = :runId")
    suspend fun changeCount(runId: Long): Int

    @Insert
    suspend fun insertPiece(piece: TranscriptPieceEntity)

    @Insert
    suspend fun insertWords(words: List<WordEntity>)

    @Insert
    suspend fun insertChanges(changes: List<WordChangeEntity>)

    @Insert
    suspend fun insertActivity(activity: SpeakerActivityEntity)

    @Upsert
    suspend fun saveEngineState(state: EngineStateEntity)

    @Upsert
    suspend fun saveRunWords(words: RunWordsEntity)

    @Insert
    suspend fun insertSpeakers(speakers: List<SpeakerEntity>): List<Long>

    @Insert
    suspend fun insertWordSpeakers(wordSpeakers: List<WordSpeakerEntity>)

    @Insert
    suspend fun insertUtterances(utterances: List<UtteranceEntity>)

    @Query(
        """
        UPDATE processing_runs SET processed_samples = :nextSample, used_device = :device, accelerator_share = :acceleratorShare,
            npu_failures = :npuFailures, idle_starts = 0, updated_at = :now
        WHERE id = :runId
        """,
    )
    suspend fun setProgress(
        runId: Long,
        nextSample: Long,
        device: ComputeDevice?,
        acceleratorShare: Double?,
        npuFailures: Int,
        now: Long,
    )

    @Query(
        """
        UPDATE processing_runs SET processed_samples = 0, used_device = NULL, accelerator_share = NULL,
            npu_model_id = NULL, npu_model_revision = NULL, npu_model_sha256 = NULL, updated_at = :now
        WHERE id = :runId
        """,
    )
    suspend fun clearProgress(runId: Long, now: Long)

    @Query(
        """
        UPDATE processing_runs SET state = 'DONE', pause_reason = NULL, processed_samples = total_samples, updated_at = :now
        WHERE id = :runId
        """,
    )
    suspend fun markDone(runId: Long, now: Long)

    @Query("DELETE FROM edits WHERE run_id = :runId")
    suspend fun deleteEdits(runId: Long)

    @Query("DELETE FROM utterances WHERE run_id = :runId")
    suspend fun deleteUtterances(runId: Long)

    @Query("DELETE FROM word_speakers WHERE run_id = :runId")
    suspend fun deleteWordSpeakers(runId: Long)

    @Query("DELETE FROM speakers WHERE run_id = :runId")
    suspend fun deleteSpeakers(runId: Long)

    @Query("DELETE FROM transcript_pieces WHERE run_id = :runId")
    suspend fun deletePieces(runId: Long)

    @Query("DELETE FROM speaker_activity WHERE run_id = :runId")
    suspend fun deleteActivity(runId: Long)

    @Query("DELETE FROM engine_states WHERE run_id = :runId")
    suspend fun deleteEngineState(runId: Long)

    @Query("DELETE FROM run_words WHERE run_id = :runId")
    suspend fun deleteRunWords(runId: Long)
}
