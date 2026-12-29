package app.malgyeol.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Transaction
import app.malgyeol.core.database.entity.Correction
import app.malgyeol.core.database.entity.EditEntity
import app.malgyeol.core.database.entity.SpeakerEditEntity
import app.malgyeol.core.database.entity.SpeakerEntity
import app.malgyeol.core.database.entity.SpeakerLabel
import app.malgyeol.core.database.entity.UtteranceEditEntity
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.entity.WordEntity
import app.malgyeol.core.database.model.EditKind
import app.malgyeol.core.database.model.UndoResult

/** 고친 기록과, 그것을 읽는 데 필요한 것. */
internal class EditHistory(
    val edits: List<EditEntity>,
    val utteranceEdits: List<UtteranceEditEntity>,
    val speakerEdits: List<SpeakerEditEntity>,
    val speakers: List<SpeakerEntity>,
    /** 고친 적이 있는 발화만. */
    val utterances: Map<Long, UtteranceEntity>,
    /** 그 발화의 원문. */
    val originals: Map<Long, String>,
)

/**
 * 전사 결과를 고치고 되돌린다.
 *
 * 바꾸는 것과 기록하는 것은 늘 한 트랜잭션이다. 모델이 낸 단어, 구간, 화자는 읽기만 한다.
 */
@Dao
internal interface EditDao {
    /**
     * 발화마다 [change] 를 물어 한 번의 고치기로 남긴다. 이미 둘로 나눈 발화는 건너뛴다.
     *
     * @return 고치기의 id. 달라진 것이 없으면 null.
     */
    @Transaction
    suspend fun correct(
        kind: EditKind,
        utteranceIds: Collection<Long>,
        now: Long,
        change: suspend (UtteranceEntity) -> Correction,
    ): Long? {
        val changed = utteranceIds.mapNotNull { id ->
            val row = shown(id) ?: return@mapNotNull null
            val new = change(row)
            if (new == row.correction) null else row to new
        }
        if (changed.isEmpty()) return null
        val edit = insertEdit(EditEntity(runId = changed.first().first.runId, kind = kind, createdAt = now))
        for ((row, new) in changed) {
            insertUtteranceEdit(UtteranceEditEntity(editId = edit, utteranceId = row.id, previous = row.correction, new = new))
            write(row.id, new)
        }
        return edit
    }

    @Transaction
    suspend fun relabel(kind: EditKind, speakerId: Long, now: Long, change: suspend (SpeakerEntity) -> SpeakerLabel): Long? {
        val speaker = speaker(speakerId) ?: return null
        val new = change(speaker)
        if (new == speaker.label) return null
        val edit = insertEdit(EditEntity(runId = transcription(speaker.runId), kind = kind, createdAt = now))
        insertSpeakerEdit(SpeakerEditEntity(editId = edit, speakerId = speakerId, previous = speaker.label, new = new))
        write(speakerId, new)
        return edit
    }

    /** 단어 [secondFrom] 앞에서 둘로 나눈다. 글은 나눈 뒤 각각 보일 글이다. */
    @Transaction
    suspend fun split(utteranceId: Long, secondFrom: Int, firstText: String, secondText: String, now: Long): Long? {
        val row = shown(utteranceId) ?: return null
        val first = row.firstWord ?: return null
        val last = row.lastWord ?: return null
        if (secondFrom !in first + 1..last) return null
        val edit = insertEdit(EditEntity(runId = row.runId, kind = EditKind.SPLIT, createdAt = now))
        insertUtteranceEdit(UtteranceEditEntity(editId = edit, utteranceId = row.id, previous = row.correction, new = row.correction))
        for ((range, text) in listOf(first until secondFrom to firstText, secondFrom..last to secondText)) {
            val words = words(row.runId, range.first, range.last)
            val original = words.joinToString(" ") { it.text }
            insertUtterance(
                row.copy(
                    id = 0, firstWord = range.first, lastWord = range.last,
                    startMillis = words.first().startMillis, endMillis = words.last().endMillis,
                    correction = row.correction.copy(text = text.takeIf { it != original }), splitFrom = row.id,
                ),
            )
        }
        return edit
    }

    /** 고치기 하나를 통째로 되돌린다. 그 뒤에 또 고친 것은 건드리지 않는다. */
    @Transaction
    suspend fun undo(editId: Long, now: Long): UndoResult {
        val edit = edit(editId)?.takeIf { it.undoneAt == null } ?: return UndoResult.NOTHING
        val results = if (edit.kind == EditKind.SPLIT) {
            utteranceEdits(editId).map { joinBack(it.utteranceId) }
        } else {
            utteranceEdits(editId).map { revert(it) } + speakerEdits(editId).map { revert(it) }
        }
        if (results.none { it }) return UndoResult.NOTHING
        markUndone(editId, now)
        return if (results.all { it }) UndoResult.ALL else UndoResult.PARTLY
    }

    private suspend fun revert(change: UtteranceEditEntity): Boolean {
        val restored = shown(change.utteranceId)?.correction?.without(change.previous, change.new) ?: return false
        write(change.utteranceId, restored)
        return true
    }

    private suspend fun revert(change: SpeakerEditEntity): Boolean {
        val restored = speaker(change.speakerId)?.label?.without(change.previous, change.new) ?: return false
        // 그 사이 거꾸로 합쳤으면 서로를 가리키게 된다.
        if (restored.mergedInto != null && root(restored.mergedInto) == change.speakerId) return false
        write(change.speakerId, restored)
        return true
    }

    private suspend fun joinBack(utteranceId: Long): Boolean {
        if (hasLiveEditsOnParts(utteranceId)) return false
        deleteParts(utteranceId)
        deleteEmptyEdits()
        return true
    }

    /** 합친 화자를 따라가 마지막에 남는 화자. */
    suspend fun root(speakerId: Long): Long {
        var id = speakerId
        while (true) id = speaker(id)?.label?.mergedInto ?: return id
    }

    /**
     * 쓰지 않는 「사람이 만든 화자」가 있으면 그것을 쓴다. 만들었다 되돌릴 때마다 화자 번호가 건너뛰지 않게 한다.
     * 되돌리면 다시 나타날 화자는 쓰지 않는다. 두 사람이 한 화자로 묶이게 된다.
     */
    suspend fun newSpeaker(transcriptionId: Long): Long {
        val run = diarization(transcriptionId)
        return unusedSpeaker(run) ?: insertSpeaker(SpeakerEntity(runId = run, slot = null))
    }

    suspend fun originalText(row: UtteranceEntity): String = when {
        row.piece != null -> pieceText(row.runId, row.piece).trim()
        row.firstWord != null && row.lastWord != null -> words(row.runId, row.firstWord, row.lastWord).joinToString(" ") { it.text }
        else -> ""
    }

    @Transaction
    suspend fun history(recordingId: String): EditHistory {
        val utteranceEdits = utteranceEditsOf(recordingId)
        val utterances = utteranceEdits.map { it.utteranceId }.distinct().mapNotNull { utterance(it) }
        return EditHistory(
            editsOf(recordingId), utteranceEdits, speakerEditsOf(recordingId), speakersOf(recordingId),
            utterances.associateBy { it.id }, utterances.associate { it.id to originalText(it) },
        )
    }

    // ---- 위의 묶음 안에서만 쓰는 조각 ----

    @Query("SELECT * FROM utterances WHERE id = :id")
    suspend fun utterance(id: Long): UtteranceEntity?

    /** 둘로 나눈 발화는 더는 보이지 않으므로 고칠 수 없다. */
    @Query("SELECT * FROM utterances AS said WHERE id = :id AND NOT EXISTS (SELECT 1 FROM utterances WHERE split_from = said.id)")
    suspend fun shown(id: Long): UtteranceEntity?

    @Query("SELECT * FROM words WHERE run_id = :runId AND ordinal BETWEEN :first AND :last ORDER BY ordinal")
    suspend fun words(runId: Long, first: Int, last: Int): List<WordEntity>

    @Query("SELECT text FROM transcript_pieces WHERE run_id = :runId AND ordinal = :ordinal")
    suspend fun pieceText(runId: Long, ordinal: Int): String

    @Query("SELECT * FROM speakers WHERE id = :id")
    suspend fun speaker(id: Long): SpeakerEntity?

    @Query("SELECT * FROM edits WHERE id = :id")
    suspend fun edit(id: Long): EditEntity?

    @Query("SELECT * FROM utterance_edits WHERE edit_id = :editId ORDER BY id")
    suspend fun utteranceEdits(editId: Long): List<UtteranceEditEntity>

    @Query("SELECT * FROM speaker_edits WHERE edit_id = :editId ORDER BY id")
    suspend fun speakerEdits(editId: Long): List<SpeakerEditEntity>

    @Query(
        """
        SELECT edits.* FROM edits JOIN processing_runs AS run ON run.id = edits.run_id
        WHERE run.recording_id = :recordingId ORDER BY edits.id DESC
        """,
    )
    suspend fun editsOf(recordingId: String): List<EditEntity>

    @Query(
        """
        SELECT changed.* FROM utterance_edits AS changed JOIN edits ON edits.id = changed.edit_id
        JOIN processing_runs AS run ON run.id = edits.run_id
        WHERE run.recording_id = :recordingId ORDER BY changed.id
        """,
    )
    suspend fun utteranceEditsOf(recordingId: String): List<UtteranceEditEntity>

    @Query(
        """
        SELECT changed.* FROM speaker_edits AS changed JOIN edits ON edits.id = changed.edit_id
        JOIN processing_runs AS run ON run.id = edits.run_id
        WHERE run.recording_id = :recordingId ORDER BY changed.id
        """,
    )
    suspend fun speakerEditsOf(recordingId: String): List<SpeakerEditEntity>

    @Query(
        """
        SELECT speaker.* FROM speakers AS speaker JOIN processing_runs AS run ON run.id = speaker.run_id
        WHERE run.recording_id = :recordingId ORDER BY speaker.id
        """,
    )
    suspend fun speakersOf(recordingId: String): List<SpeakerEntity>

    @Query(
        """
        SELECT said.id FROM processing_runs AS said JOIN processing_runs AS run ON run.recording_id = said.recording_id
        WHERE run.id = :diarizationId AND said.stage = 'TRANSCRIBE'
        """,
    )
    suspend fun transcription(diarizationId: Long): Long

    @Query(
        """
        SELECT heard.id FROM processing_runs AS heard JOIN processing_runs AS run ON run.recording_id = heard.recording_id
        WHERE run.id = :transcriptionId AND heard.stage = 'DIARIZE'
        """,
    )
    suspend fun diarization(transcriptionId: Long): Long

    @Query(
        """
        SELECT id FROM speakers AS speaker WHERE run_id = :runId AND slot IS NULL AND name IS NULL AND merged_into IS NULL
            AND NOT EXISTS (SELECT 1 FROM utterances WHERE edited_speaker_id = speaker.id)
            AND NOT EXISTS (SELECT 1 FROM speakers WHERE merged_into = speaker.id)
            AND NOT EXISTS (
                SELECT 1 FROM utterance_edits AS changed JOIN edits ON edits.id = changed.edit_id
                WHERE edits.undone_at IS NULL AND speaker.id IN (changed.previous_speaker_id, changed.new_speaker_id)
            )
            AND NOT EXISTS (
                SELECT 1 FROM speaker_edits AS changed JOIN edits ON edits.id = changed.edit_id
                WHERE edits.undone_at IS NULL AND changed.speaker_id = speaker.id
            )
        ORDER BY id LIMIT 1
        """,
    )
    suspend fun unusedSpeaker(runId: Long): Long?

    @Query(
        """
        SELECT EXISTS (
            SELECT 1 FROM utterance_edits AS changed JOIN edits ON edits.id = changed.edit_id
            JOIN utterances AS part ON part.id = changed.utterance_id
            WHERE part.split_from = :utteranceId AND edits.undone_at IS NULL
        )
        """,
    )
    suspend fun hasLiveEditsOnParts(utteranceId: Long): Boolean

    @Query("DELETE FROM utterances WHERE split_from = :utteranceId")
    suspend fun deleteParts(utteranceId: Long)

    /** 나눴던 발화와 함께 내용이 사라진 기록을 치운다. */
    @Query(
        """
        DELETE FROM edits WHERE NOT EXISTS (SELECT 1 FROM utterance_edits WHERE edit_id = edits.id)
            AND NOT EXISTS (SELECT 1 FROM speaker_edits WHERE edit_id = edits.id)
        """,
    )
    suspend fun deleteEmptyEdits()

    suspend fun write(utteranceId: Long, correction: Correction) =
        setCorrection(utteranceId, correction.text, correction.isSpeakerSet, correction.speakerId)

    suspend fun write(speakerId: Long, label: SpeakerLabel) = setLabel(speakerId, label.name, label.mergedInto)

    @Query("UPDATE utterances SET edited_text = :text, edited_speaker_set = :isSpeakerSet, edited_speaker_id = :speakerId WHERE id = :id")
    suspend fun setCorrection(id: Long, text: String?, isSpeakerSet: Boolean, speakerId: Long?)

    @Query("UPDATE speakers SET name = :name, merged_into = :mergedInto WHERE id = :id")
    suspend fun setLabel(id: Long, name: String?, mergedInto: Long?)

    @Query("UPDATE edits SET undone_at = :now WHERE id = :id")
    suspend fun markUndone(id: Long, now: Long)

    @Insert
    suspend fun insertEdit(edit: EditEntity): Long

    @Insert
    suspend fun insertUtteranceEdit(edit: UtteranceEditEntity)

    @Insert
    suspend fun insertSpeakerEdit(edit: SpeakerEditEntity)

    @Insert
    suspend fun insertUtterance(utterance: UtteranceEntity)

    @Insert
    suspend fun insertSpeaker(speaker: SpeakerEntity): Long
}

/**
 * 고치기 하나([previous] → [new])가 바꾼 것만 되돌린 값. 그 뒤에 또 바뀌었으면 null.
 *
 * 글을 고친 뒤 화자를 바꿨어도 글만 따로 되돌릴 수 있도록 글과 화자를 따로 본다.
 */
internal fun Correction.without(previous: Correction, new: Correction): Correction? {
    val isTextChange = previous.text != new.text
    val isSpeakerChange = previous.pickedSpeaker != new.pickedSpeaker
    if (isTextChange && text != new.text || isSpeakerChange && pickedSpeaker != new.pickedSpeaker) return null
    val speaker = if (isSpeakerChange) previous else this
    return Correction(if (isTextChange) previous.text else text, speaker.isSpeakerSet, speaker.speakerId)
}

private val Correction.pickedSpeaker get() = isSpeakerSet to speakerId

internal fun SpeakerLabel.without(previous: SpeakerLabel, new: SpeakerLabel): SpeakerLabel? {
    val isNameChange = previous.name != new.name
    val isMergeChange = previous.mergedInto != new.mergedInto
    if (isNameChange && name != new.name || isMergeChange && mergedInto != new.mergedInto) return null
    return SpeakerLabel(if (isNameChange) previous.name else name, if (isMergeChange) previous.mergedInto else mergedInto)
}
