package app.malgyeol.core.database.dao

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Embedded
import androidx.room3.Query
import androidx.room3.Transaction
import app.malgyeol.core.database.entity.SpeakerEntity
import app.malgyeol.core.database.entity.TranscriptPieceEntity
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.entity.WordChangeEntity

/** 단어 하나와 그 화자. 화자를 정하기 전이면 [speakerId] 부터는 모두 비어 있다. */
internal data class WordRow(
    val ordinal: Int,
    val piece: Int,
    @ColumnInfo(name = "start_ms") val startMillis: Long,
    @ColumnInfo(name = "end_ms") val endMillis: Long,
    val text: String,
    @ColumnInfo(name = "is_recovered") val isRecovered: Boolean,
    @ColumnInfo(name = "speaker_id") val speakerId: Long?,
    @ColumnInfo(name = "is_uncertain") val isUncertain: Boolean?,
    @ColumnInfo(name = "is_overlapped") val isOverlapped: Boolean?,
    @ColumnInfo(name = "other_speaker_id") val otherSpeakerId: Long?,
)

/** 한순간의 결과 전부. 따로 읽으면 화자와 단어가 서로 다른 때의 것일 수 있다. */
internal class TranscriptSnapshot(
    val pieces: List<TranscriptPieceEntity>,
    val words: List<WordRow>,
    val changes: List<WordChangeEntity>,
    val speakers: List<SpeakerEntity>,
    val utterances: List<UtteranceEntity>,
)

/** 찾은 줄 하나. 발화이거나, 화자를 나누기 전이면 받아 적은 구간이다. */
internal data class FoundRow(
    @ColumnInfo(name = "recording_id") val recordingId: String,
    /** 이 녹음에서 찾은 줄의 수. */
    val total: Int,
    /** 발화의 id 이거나 구간의 순번. */
    @ColumnInfo(name = "line_id") val lineId: Long,
    @ColumnInfo(name = "start_ms") val startMillis: Long,
    val text: String,
    /** 화자를 정한 발화다. */
    @ColumnInfo(name = "is_attributed") val isAttributed: Boolean,
    @ColumnInfo(name = "speaker_id") val speakerId: Long?,
    /** 모델이 골랐고 단어가 모두 불확실하다. */
    @ColumnInfo(name = "is_guess") val isGuess: Boolean,
)

/** @property isUsed 지금 보이는 줄에 이 화자가 붙어 있다. */
internal data class SpeakerInRecording(
    @ColumnInfo(name = "recording_id") val recordingId: String,
    @ColumnInfo(name = "is_used") val isUsed: Boolean,
    @Embedded val speaker: SpeakerEntity,
)

/** 한순간의 찾은 줄과 화자. */
internal class FoundInDatabase(val lines: List<FoundRow>, val speakers: List<SpeakerInRecording>)

/** 전사 결과를 읽는다. 고치는 것은 [EditDao] 가 한다. */
@Dao
internal interface TranscriptDao {
    @Transaction
    suspend fun snapshot(recordingId: String) =
        TranscriptSnapshot(
            pieces(recordingId), words(recordingId), changes(recordingId), speakers(recordingId), utterances(recordingId),
        )

    @Transaction
    suspend fun found(query: String, limit: Int, expanded: Set<String>): FoundInDatabase {
        val lines = foundLines(query, limit, expanded)
        return FoundInDatabase(lines, if (lines.isEmpty()) emptyList() else allSpeakers())
    }

    /** 휴지통에 없는 모든 녹음의 화자. 녹음마다 id 순서다. 둘로 나눠 보이지 않는 발화는 세지 않는다. */
    @Query(
        """
        SELECT run.recording_id, speaker.*, EXISTS (
            SELECT 1 FROM utterances AS said WHERE said.speaker_id = speaker.id AND said.edited_speaker_set = 0
                AND NOT EXISTS (SELECT 1 FROM utterances AS part WHERE part.split_from = said.id)
        ) OR EXISTS (
            SELECT 1 FROM utterances AS said WHERE said.edited_speaker_id = speaker.id AND said.edited_speaker_set = 1
                AND NOT EXISTS (SELECT 1 FROM utterances AS part WHERE part.split_from = said.id)
        ) AS is_used
        FROM speakers AS speaker JOIN processing_runs AS run ON run.id = speaker.run_id
            JOIN recordings AS kept ON kept.id = run.recording_id AND kept.trashed_at IS NULL
        ORDER BY speaker.id
        """,
    )
    suspend fun allSpeakers(): List<SpeakerInRecording>

    // ---- 위의 묶음 안에서만 쓰는 조각 ----

    /**
     * 휴지통에 없는 녹음에서, 띄어쓰기를 뺀 글에 [query] 가 든 줄. 녹음마다 앞에서 [limit] 개까지, [expanded] 에 든 녹음은 모두.
     *
     * 화면의 줄과 같은 것을 본다. 둘로 나눈 발화는 빼고, 화자를 나누기 전이면 구간을 본다.
     * 고친 글은 빈칸 하나로만 띄어 저장하므로(`tidy`) 다른 공백은 보지 않아도 된다.
     *
     * @param query 띄어쓰기를 빼고 영문을 소문자로 바꾼 것.
     */
    @Query(
        """
        WITH found AS (
            SELECT run.recording_id, said.id AS line_id, said.start_ms, COALESCE(said.edited_text, said.original_text) AS text,
                1 AS is_attributed
            FROM utterances AS said JOIN processing_runs AS run ON run.id = said.run_id
                JOIN recordings AS kept ON kept.id = run.recording_id AND kept.trashed_at IS NULL
            WHERE instr(lower(replace(COALESCE(said.edited_text, said.original_text), ' ', '')), :query) > 0
                AND NOT EXISTS (SELECT 1 FROM utterances AS part WHERE part.split_from = said.id)
            UNION ALL
            SELECT run.recording_id, piece.ordinal, COALESCE(
                    (SELECT min(start_ms) FROM words WHERE words.run_id = piece.run_id AND words.piece = piece.ordinal),
                    piece.begin_sample / 16
                ), piece.text, 0
            FROM processing_runs AS run JOIN transcript_pieces AS piece ON piece.run_id = run.id
                JOIN recordings AS kept ON kept.id = run.recording_id AND kept.trashed_at IS NULL
            WHERE NOT EXISTS (SELECT 1 FROM utterances WHERE utterances.run_id = run.id)
                AND instr(lower(replace(piece.text, ' ', '')), :query) > 0
        ), numbered AS (
            SELECT *, ROW_NUMBER() OVER (PARTITION BY recording_id ORDER BY start_ms, line_id) AS nth,
                COUNT(*) OVER (PARTITION BY recording_id) AS total
            FROM found
        )
        SELECT numbered.recording_id, numbered.total, numbered.line_id, numbered.start_ms, numbered.text, numbered.is_attributed,
            CASE WHEN said.edited_speaker_set = 1 THEN said.edited_speaker_id ELSE said.speaker_id END AS speaker_id,
            said.edited_speaker_set IS 0 AND NOT EXISTS (
                SELECT 1 FROM word_speakers AS word
                WHERE word.run_id = said.run_id AND word.word BETWEEN said.first_word AND said.last_word AND word.is_uncertain = 0
            ) AS is_guess
        FROM numbered LEFT JOIN utterances AS said ON numbered.is_attributed = 1 AND said.id = numbered.line_id
        WHERE numbered.nth <= :limit OR numbered.recording_id IN (:expanded)
        ORDER BY numbered.recording_id, numbered.nth
        """,
    )
    suspend fun foundLines(query: String, limit: Int, expanded: Set<String>): List<FoundRow>

    @Query(
        """
        SELECT piece.* FROM transcript_pieces AS piece JOIN processing_runs AS run ON run.id = piece.run_id
        WHERE run.recording_id = :recordingId ORDER BY piece.ordinal
        """,
    )
    suspend fun pieces(recordingId: String): List<TranscriptPieceEntity>

    @Query(
        """
        SELECT word.ordinal, word.piece, word.start_ms, word.end_ms, word.text, word.is_recovered,
            said.speaker_id, said.is_uncertain, said.is_overlapped, said.other_speaker_id
        FROM words AS word JOIN processing_runs AS run ON run.id = word.run_id
        LEFT JOIN word_speakers AS said ON said.run_id = word.run_id AND said.word = word.ordinal
        WHERE run.recording_id = :recordingId ORDER BY word.ordinal
        """,
    )
    suspend fun words(recordingId: String): List<WordRow>

    @Query(
        """
        SELECT change.* FROM word_changes AS change JOIN processing_runs AS run ON run.id = change.run_id
        WHERE run.recording_id = :recordingId ORDER BY change.ordinal
        """,
    )
    suspend fun changes(recordingId: String): List<WordChangeEntity>

    @Query(
        """
        SELECT speaker.* FROM speakers AS speaker JOIN processing_runs AS run ON run.id = speaker.run_id
        WHERE run.recording_id = :recordingId ORDER BY speaker.id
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
}
