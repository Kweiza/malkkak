package app.malgyeol.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import app.malgyeol.core.database.entity.CheckpointEntity
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.entity.SpeakerActivityEntity
import app.malgyeol.core.database.entity.SpeakerEntity
import app.malgyeol.core.database.entity.UtteranceEditEntity
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.entity.WordEntity
import app.malgyeol.core.database.entity.WordSpeakerEntity
import app.malgyeol.core.database.model.EditSource
import app.malgyeol.core.database.model.RunState
import kotlinx.coroutines.flow.Flow

/**
 * 전사와 화자 분리 결과.
 *
 * 단어와 확률에는 고치는 함수를 두지 않는다. 원본은 지울 수만 있고, 지우는 길도 처리나 녹음을
 * 통째로 지우는 것뿐이다. 결과와 체크포인트는 늘 한 트랜잭션에 들어가므로 앱이 언제 죽어도
 * 둘이 어긋나지 않는다.
 */
@Dao
interface TranscriptDao {
    @Insert
    suspend fun insertRun(run: ProcessingRunEntity): Long

    @Query("SELECT * FROM processing_runs WHERE recording_id = :recordingId ORDER BY created_at DESC, id DESC")
    fun observeRuns(recordingId: String): Flow<List<ProcessingRunEntity>>

    @Query("UPDATE processing_runs SET state = :state, error_code = :errorCode, updated_at = :now WHERE id = :runId")
    suspend fun setRunState(runId: Long, state: RunState, errorCode: String?, now: Long)

    @Query("SELECT * FROM processing_checkpoints WHERE run_id = :runId")
    suspend fun checkpoint(runId: Long): CheckpointEntity?

    @Transaction
    suspend fun commitWords(words: List<WordEntity>, checkpoint: CheckpointEntity) {
        insertWords(words)
        advance(checkpoint)
    }

    @Transaction
    suspend fun commitSpeakerActivity(activity: SpeakerActivityEntity, checkpoint: CheckpointEntity) {
        insertSpeakerActivity(activity)
        advance(checkpoint)
    }

    @Query("SELECT * FROM words WHERE run_id = :runId ORDER BY ordinal")
    suspend fun words(runId: Long): List<WordEntity>

    @Query("SELECT * FROM speaker_activity WHERE run_id = :runId ORDER BY chunk")
    suspend fun speakerActivity(runId: Long): List<SpeakerActivityEntity>

    @Insert
    suspend fun insertSpeakers(speakers: List<SpeakerEntity>): List<Long>

    @Insert
    suspend fun insertWordSpeakers(wordSpeakers: List<WordSpeakerEntity>)

    @Insert
    suspend fun insertUtterances(utterances: List<UtteranceEntity>): List<Long>

    @Query("SELECT * FROM utterances WHERE run_id = :runId ORDER BY start_ms, id")
    fun observeUtterances(runId: Long): Flow<List<UtteranceEntity>>

    /** 발화의 원문. 고친 뒤에도 늘 모델이 낸 단어에서 다시 만든다. */
    @Transaction
    suspend fun originalText(utteranceId: Long): String {
        val utterance = utterance(utteranceId)
        return wordTexts(utterance.runId, utterance.firstWord, utterance.lastWord).joinToString(" ")
    }

    /** 발화를 고치고 기록을 남긴다. [text] 가 null 이면 원문으로 되돌린다. */
    @Transaction
    suspend fun editUtterance(utteranceId: Long, text: String?, source: EditSource, now: Long) {
        val previous = utterance(utteranceId).editedText
        if (previous == text) return
        insertEdit(
            UtteranceEditEntity(
                utteranceId = utteranceId, previousText = previous, newText = text, source = source, createdAt = now,
            ),
        )
        setEditedText(utteranceId, text)
    }

    @Query("SELECT * FROM utterance_edits WHERE utterance_id = :utteranceId ORDER BY id")
    suspend fun edits(utteranceId: Long): List<UtteranceEditEntity>

    // ---- 위의 묶음 안에서만 쓰는 조각 ----

    @Transaction
    suspend fun advance(checkpoint: CheckpointEntity) {
        saveCheckpoint(checkpoint)
        setProcessed(checkpoint.runId, checkpoint.processedMillis, checkpoint.updatedAt)
    }

    @Insert
    suspend fun insertWords(words: List<WordEntity>)

    @Insert
    suspend fun insertSpeakerActivity(activity: SpeakerActivityEntity)

    @Upsert
    suspend fun saveCheckpoint(checkpoint: CheckpointEntity)

    @Query("UPDATE processing_runs SET processed_ms = :processedMillis, updated_at = :now WHERE id = :runId")
    suspend fun setProcessed(runId: Long, processedMillis: Long, now: Long)

    @Query("SELECT * FROM utterances WHERE id = :id")
    suspend fun utterance(id: Long): UtteranceEntity

    @Query("SELECT text FROM words WHERE run_id = :runId AND ordinal BETWEEN :first AND :last ORDER BY ordinal")
    suspend fun wordTexts(runId: Long, first: Int, last: Int): List<String>

    @Query("UPDATE utterances SET edited_text = :text WHERE id = :id")
    suspend fun setEditedText(id: Long, text: String?)

    @Insert
    suspend fun insertEdit(edit: UtteranceEditEntity)
}
