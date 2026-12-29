package app.malgyeol.core.database.dao

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Transaction
import app.malgyeol.core.database.entity.SpeakerEntity
import app.malgyeol.core.database.entity.TranscriptPieceEntity
import app.malgyeol.core.database.entity.UtteranceEditEntity
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.model.EditSource

/** 단어 하나와 그 화자. 화자를 정하기 전이면 [speakerId] 부터는 모두 비어 있다. */
internal data class WordRow(
    val ordinal: Int,
    val piece: Int,
    @ColumnInfo(name = "start_ms") val startMillis: Long,
    @ColumnInfo(name = "end_ms") val endMillis: Long,
    val text: String,
    @ColumnInfo(name = "speaker_id") val speakerId: Long?,
    @ColumnInfo(name = "is_uncertain") val isUncertain: Boolean?,
    @ColumnInfo(name = "is_overlapped") val isOverlapped: Boolean?,
    @ColumnInfo(name = "other_speaker_id") val otherSpeakerId: Long?,
)

/** 한순간의 결과 전부. 따로 읽으면 화자와 단어가 서로 다른 때의 것일 수 있다. */
internal class TranscriptSnapshot(
    val pieces: List<TranscriptPieceEntity>,
    val words: List<WordRow>,
    val speakers: List<SpeakerEntity>,
    val utterances: List<UtteranceEntity>,
)

/** 전사 결과를 보고 고친다. 고치는 것은 발화의 글뿐이다. */
@Dao
internal interface TranscriptDao {
    @Transaction
    suspend fun snapshot(recordingId: String) =
        TranscriptSnapshot(pieces(recordingId), words(recordingId), speakers(recordingId), utterances(recordingId))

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

    @Query(
        """
        SELECT piece.* FROM transcript_pieces AS piece JOIN processing_runs AS run ON run.id = piece.run_id
        WHERE run.recording_id = :recordingId ORDER BY piece.ordinal
        """,
    )
    suspend fun pieces(recordingId: String): List<TranscriptPieceEntity>

    @Query(
        """
        SELECT word.ordinal, word.piece, word.start_ms, word.end_ms, word.text,
            said.speaker_id, said.is_uncertain, said.is_overlapped, said.other_speaker_id
        FROM words AS word JOIN processing_runs AS run ON run.id = word.run_id
        LEFT JOIN word_speakers AS said ON said.run_id = word.run_id AND said.word = word.ordinal
        WHERE run.recording_id = :recordingId ORDER BY word.ordinal
        """,
    )
    suspend fun words(recordingId: String): List<WordRow>

    @Query(
        """
        SELECT speaker.* FROM speakers AS speaker JOIN processing_runs AS run ON run.id = speaker.run_id
        WHERE run.recording_id = :recordingId ORDER BY speaker.slot
        """,
    )
    suspend fun speakers(recordingId: String): List<SpeakerEntity>

    @Query(
        """
        SELECT said.* FROM utterances AS said JOIN processing_runs AS run ON run.id = said.run_id
        WHERE run.recording_id = :recordingId ORDER BY said.start_ms, said.id
        """,
    )
    suspend fun utterances(recordingId: String): List<UtteranceEntity>

    @Query("SELECT * FROM utterances WHERE id = :id")
    suspend fun utterance(id: Long): UtteranceEntity

    @Query("UPDATE utterances SET edited_text = :text WHERE id = :id")
    suspend fun setEditedText(id: Long, text: String?)

    @Insert
    suspend fun insertEdit(edit: UtteranceEditEntity)
}
