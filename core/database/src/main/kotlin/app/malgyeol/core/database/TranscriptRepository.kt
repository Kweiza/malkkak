package app.malgyeol.core.database

import app.malgyeol.core.database.dao.EditHistory
import app.malgyeol.core.database.dao.TranscriptSnapshot
import app.malgyeol.core.database.dao.WordRow
import app.malgyeol.core.database.entity.Correction
import app.malgyeol.core.database.entity.SpeakerEntity
import app.malgyeol.core.database.entity.UtteranceEditEntity
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.model.EditChange
import app.malgyeol.core.database.model.EditKind
import app.malgyeol.core.database.model.LinePlace
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.LineWord
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.database.model.Transcript
import app.malgyeol.core.database.model.TranscriptEdit
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.inference.SpeechAudio
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** 전사 결과를 읽는 창구. 고치는 것은 [TranscriptEditor] 가 한다. */
@Singleton
class TranscriptRepository @Inject constructor(private val database: MalgyeolDatabase) {
    /**
     * 화면도 내보내기도 이것으로 읽는다. 한 번만 필요하면 `first()` 를 붙인다.
     *
     * 처리하는 동안에도 조각이 저장될 때마다 새로 나온다.
     */
    fun observe(recordingId: String, version: TranscriptVersion = TranscriptVersion.CORRECTED): Flow<Transcript> =
        observe(RESULT_TABLES) { database.transcripts().snapshot(recordingId).toTranscript(version) }

    /** 고친 기록. 새것이 먼저다. */
    fun observeEdits(recordingId: String): Flow<List<TranscriptEdit>> =
        observe(EDIT_TABLES) { database.edits().history(recordingId).toEdits() }

    private fun <T> observe(tables: Array<String>, read: suspend () -> T): Flow<T> =
        database.invalidationTracker.createFlow(*tables)
            .conflate()
            .map { read() }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    private companion object {
        val RESULT_TABLES = arrayOf("transcript_pieces", "words", "word_speakers", "speakers", "utterances")
        val EDIT_TABLES = arrayOf("edits", "speakers", "utterances")
    }
}

/** 한 녹음의 화자. [rows] 는 id 순서다. */
private class People(rows: List<SpeakerEntity>, private val followsMerges: Boolean) {
    private val rowById = rows.associateBy { it.id }
    private val speakerById = rows.mapIndexed { i, row -> row.id to Speaker(row.id, number = i + 1, row.label.name) }.toMap()

    /** 합쳤으면 합친 뒤의 사람. */
    operator fun get(id: Long?): Speaker? {
        var row = rowById[id] ?: return null
        while (followsMerges) row = rowById[row.label.mergedInto] ?: break
        return speakerById[row.id]
    }

    /** 합치기를 따라가지 않은 그 사람. */
    fun exactly(id: Long?): Speaker? = speakerById[id]

    /** 모델이 찾은 화자는 언제나, 사람이 만든 화자는 누구든 그 화자일 때만 보인다. 만들었다 되돌린 화자를 숨긴다. */
    fun shown(used: Set<Long>): List<Speaker> = rowById.values
        .filter { if (followsMerges) it.label.mergedInto == null && (it.slot != null || it.id in used) else it.slot != null }
        .mapNotNull { speakerById[it.id] }

    fun merged(): Map<Long, List<Speaker>> =
        if (!followsMerges) emptyMap()
        else rowById.values.filter { it.label.mergedInto != null }
            .groupBy({ checkNotNull(get(it.id)).id }, { speakerById.getValue(it.id) })
}

internal fun TranscriptSnapshot.toTranscript(version: TranscriptVersion): Transcript {
    val isCorrected = version == TranscriptVersion.CORRECTED
    val people = People(speakers, followsMerges = isCorrected)
    if (utterances.isEmpty()) return Transcript(unattributedLines(), people.shown(emptySet()))
    val rows = if (isCorrected) {
        val split = utterances.mapNotNullTo(HashSet()) { it.splitFrom }
        utterances.filter { it.id !in split }
    } else {
        utterances.filter { it.splitFrom == null }
    }
    val lines = rows.map { line(it, if (isCorrected) it.correction else Correction(), people) }
    val used = lines.mapNotNullTo(HashSet()) { it.speaker.let { by -> (by as? LineSpeaker.Known)?.speaker?.id } }
    return Transcript(lines, people.shown(used), people.merged())
}

/** 화자를 나누기 전에는 받아 적은 구간 그대로 보여 준다. */
private fun TranscriptSnapshot.unattributedLines(): List<TranscriptLine> {
    val byPiece = words.groupBy { it.piece }
    return pieces.filter { it.text.isNotBlank() || it.isFailed }.map { piece ->
        val said = byPiece[piece.ordinal].orEmpty()
        TranscriptLine(
            id = piece.ordinal.toLong(),
            startMillis = said.firstOrNull()?.startMillis ?: SpeechAudio.samplesToMillis(piece.beginSample),
            endMillis = said.lastOrNull()?.endMillis ?: SpeechAudio.samplesToMillis(piece.endSample),
            speaker = LineSpeaker.Pending,
            text = piece.text.trim(),
            words = said.map { it.toLineWord(isSpeakerSettled = false, isOnePerson = false, other = null) },
            isFailed = piece.isFailed,
        )
    }
}

private fun TranscriptSnapshot.line(row: UtteranceEntity, correction: Correction, people: People): TranscriptLine {
    val untimed = row.piece?.let(pieces::get)
    val said = if (row.firstWord != null && row.lastWord != null) words.subList(row.firstWord, row.lastWord + 1) else emptyList()
    val original = untimed?.text?.trim() ?: said.joinToString(" ") { it.text }
    val speaker = people[if (correction.isSpeakerSet) correction.speakerId else row.speakerId]
    return TranscriptLine(
        id = row.id,
        startMillis = row.startMillis,
        endMillis = row.endMillis,
        speaker = when {
            speaker == null -> LineSpeaker.Unknown
            correction.isSpeakerSet -> LineSpeaker.Known(speaker)
            said.all { it.isUncertain == true } -> LineSpeaker.Likely(speaker)
            else -> LineSpeaker.Known(speaker)
        },
        text = correction.text ?: original,
        words = said.map { word ->
            val both = listOfNotNull(people[word.otherSpeakerId], people[word.speakerId])
            // 두 사람을 한 사람으로 합쳤으면 더는 함께 말한 것이 아니다.
            val isOnePerson = both.size == 2 && both[0] == both[1]
            word.toLineWord(correction.isSpeakerSet, isOnePerson, both.firstOrNull { it != speaker })
        },
        isFailed = untimed?.isFailed == true && correction.text == null,
        originalText = original,
        isSpeakerEdited = correction.isSpeakerSet,
    )
}

private fun WordRow.toLineWord(isSpeakerSettled: Boolean, isOnePerson: Boolean, other: Speaker?): LineWord {
    val isShared = isOverlapped == true && !isOnePerson
    return LineWord(
        text, startMillis, endMillis,
        isSpeakerUncertain = isUncertain == true && !isSpeakerSettled,
        isOverlapped = isShared,
        otherSpeaker = other.takeIf { isShared },
    )
}

internal fun EditHistory.toEdits(): List<TranscriptEdit> {
    val people = People(speakers, followsMerges = false)
    val said = utteranceEdits.groupBy { it.editId }
    val labels = speakerEdits.groupBy { it.editId }
    fun place(edit: UtteranceEditEntity) = LinePlace(edit.utteranceId, utterances.getValue(edit.utteranceId).startMillis)
    fun text(edit: UtteranceEditEntity) = originals.getValue(edit.utteranceId).let { original ->
        TextChange(place(edit), edit.previous.text ?: original, edit.new.text ?: original)
    }
    return edits.mapNotNull { edit ->
        val lines = said[edit.id].orEmpty()
        val label = labels[edit.id]?.firstOrNull()
        val change = when (edit.kind) {
            EditKind.TEXT -> lines.firstOrNull()?.let { EditChange.Text(text(it)) }
            EditKind.DICTIONARY -> EditChange.Terms(lines.map(::text))
            EditKind.SPLIT -> lines.firstOrNull()?.let { EditChange.Split(place(it)) }
            EditKind.SPEAKER -> lines.firstOrNull()?.let { first ->
                val to = if (first.new.isSpeakerSet) first.new.speakerId else utterances.getValue(first.utteranceId).speakerId
                EditChange.Speakers(lines.map(::place), people.exactly(to))
            }
            EditKind.RENAME -> label?.let { change ->
                people.exactly(change.speakerId)?.let { EditChange.Rename(it, change.previous.name, change.new.name) }
            }
            EditKind.MERGE -> label?.let { change ->
                val from = people.exactly(change.speakerId)
                val into = people.exactly(change.new.mergedInto)
                if (from != null && into != null) EditChange.Merge(from, into) else null
            }
            EditKind.UNMERGE -> label?.let { people.exactly(it.speakerId) }?.let { EditChange.Unmerge(it) }
        }
        change?.let { TranscriptEdit(edit.id, edit.createdAt, edit.undoneAt != null, it) }
    }
}
