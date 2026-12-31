package app.malgyeol.core.database

import app.malgyeol.core.database.dao.EditHistory
import app.malgyeol.core.database.dao.FoundInDatabase
import app.malgyeol.core.database.dao.SpeakerInRecording
import app.malgyeol.core.database.dao.TranscriptSnapshot
import app.malgyeol.core.database.dao.WordRow
import app.malgyeol.core.database.entity.Correction
import app.malgyeol.core.database.entity.UtteranceEditEntity
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.model.EditChange
import app.malgyeol.core.database.model.EditKind
import app.malgyeol.core.database.model.FoundLine
import app.malgyeol.core.database.model.FoundLines
import app.malgyeol.core.database.model.LinePlace
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.LineWord
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.database.model.Transcript
import app.malgyeol.core.database.model.TranscriptEdit
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.database.model.person
import app.malgyeol.core.inference.SpeechAudio
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** 찾은 줄이 많아도 녹음마다 이만큼만 먼저 보인다. */
const val FIRST_FOUND_LINES = 3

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

    /**
     * 휴지통에 없는 모든 녹음의 지금 보이는 글에서 [query] 가 나오는 줄. 찾은 녹음만 들어 있다.
     *
     * 띄어쓰기를 가리지 않고 말 가운데도 찾는다(`findText` 와 같다). 색인을 두지 않고 훑는다. 한 시간 녹음 200개에서
     * 넉넉히 빠르고, 글을 고칠 때마다 맞춰 둘 것도 없다. 잰 값은 ARCHITECTURE.md 의 「찾기」에 있다.
     *
     * @param expanded 찾은 줄을 [FIRST_FOUND_LINES] 개만이 아니라 모두 볼 녹음.
     */
    fun observeFound(query: String, expanded: Set<String> = emptySet()): Flow<Map<String, FoundLines>> {
        val wanted = query.filterNot(Char::isWhitespace).lowercaseAscii()
        if (wanted.isEmpty()) return flowOf(emptyMap())
        return observe(RESULT_TABLES + TRASH_TABLE) { database.transcripts().found(wanted, FIRST_FOUND_LINES, expanded).toFoundLines() }
    }

    /** 녹음마다 화자가 몇인지. [Transcript.speakers] 의 수와 같다. 화자를 나누지 않은 녹음은 없다. */
    fun observeSpeakerCounts(): Flow<Map<String, Int>> =
        observe(SPEAKER_TABLES) { database.transcripts().allSpeakers().toCounts() }

    private fun <T> observe(tables: Array<String>, read: suspend () -> T): Flow<T> =
        database.invalidationTracker.createFlow(*tables)
            .conflate()
            .map { read() }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    private companion object {
        val RESULT_TABLES = arrayOf("transcript_pieces", "words", "word_changes", "word_speakers", "speakers", "utterances")
        val SPEAKER_TABLES = arrayOf("speakers", "utterances", TRASH_TABLE)
        val EDIT_TABLES = arrayOf("edits", "speakers", "utterances")

        /** 여러 녹음을 함께 보는 것은 녹음이 휴지통에 드나들 때도 달라진다. */
        const val TRASH_TABLE = "recordings"
    }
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
    return Transcript(lines, people.shown(lines.mapNotNull { it.speaker.person?.id }), people.merged())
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
            changes = piece.text.trim().let { changes.inPiece(piece.ordinal, piece.text).locatedIn(it, it) },
        )
    }
}

private fun TranscriptSnapshot.line(row: UtteranceEntity, correction: Correction, people: People): TranscriptLine {
    val untimed = row.piece?.let(pieces::get)
    val said = if (row.firstWord != null && row.lastWord != null) words.subList(row.firstWord, row.lastWord + 1) else emptyList()
    val speaker = people.whoSaid(
        if (correction.isSpeakerSet) correction.speakerId else row.speakerId,
        isGuess = !correction.isSpeakerSet && said.all { it.isUncertain == true },
    )
    val text = correction.text ?: row.originalText
    val swapped = if (untimed != null) changes.inPiece(untimed.ordinal, untimed.text) else changes.inWords(row.firstWord ?: 0, said.map { it.text })
    return TranscriptLine(
        id = row.id,
        startMillis = row.startMillis,
        endMillis = row.endMillis,
        speaker = speaker,
        text = text,
        words = said.map { word ->
            val both = listOfNotNull(people[word.otherSpeakerId], people[word.speakerId])
            // 두 사람을 한 사람으로 합쳤으면 더는 함께 말한 것이 아니다.
            val isOnePerson = both.size == 2 && both[0] == both[1]
            word.toLineWord(correction.isSpeakerSet, isOnePerson, both.firstOrNull { it != speaker.person })
        },
        isFailed = untimed?.isFailed == true && correction.text == null,
        originalText = row.originalText,
        isSpeakerEdited = correction.isSpeakerSet,
        changes = swapped.locatedIn(row.originalText, text),
    )
}

private fun WordRow.toLineWord(isSpeakerSettled: Boolean, isOnePerson: Boolean, other: Speaker?): LineWord {
    val isShared = isOverlapped == true && !isOnePerson
    return LineWord(
        text, startMillis, endMillis,
        isSpeakerUncertain = isUncertain == true && !isSpeakerSettled,
        isOverlapped = isShared,
        otherSpeaker = other.takeIf { isShared },
        isRecovered = isRecovered,
    )
}

private fun FoundInDatabase.toFoundLines(): Map<String, FoundLines> {
    val people = speakers.groupBy({ it.recordingId }, { it.speaker }).mapValues { People(it.value, followsMerges = true) }
    return lines.groupBy { it.recordingId }.mapValues { (recordingId, rows) ->
        FoundLines(
            total = rows.first().total,
            lines = rows.map { row ->
                val speaker = when {
                    !row.isAttributed -> LineSpeaker.Pending
                    else -> people[recordingId]?.whoSaid(row.speakerId, row.isGuess) ?: LineSpeaker.Unknown
                }
                FoundLine(row.lineId, row.startMillis, speaker, row.text)
            },
        )
    }
}

private fun List<SpeakerInRecording>.toCounts(): Map<String, Int> = groupBy { it.recordingId }
    .mapValues { (_, rows) ->
        People(rows.map { it.speaker }, followsMerges = true).shown(rows.filter { it.isUsed }.map { it.speaker.id }).size
    }
    .filterValues { it > 0 }

/** SQLite 의 `lower` 와 같다. 거기서 바꾸지 않는 글자를 여기서 바꾸면 똑같이 적힌 글도 못 찾는다. */
private fun String.lowercaseAscii() = map { if (it in 'A'..'Z') it.lowercaseChar() else it }.joinToString("")

internal fun EditHistory.toEdits(): List<TranscriptEdit> {
    val people = People(speakers, followsMerges = false)
    val said = utteranceEdits.groupBy { it.editId }
    val labels = speakerEdits.groupBy { it.editId }
    fun place(edit: UtteranceEditEntity) = LinePlace(edit.utteranceId, utterances.getValue(edit.utteranceId).startMillis)
    fun text(edit: UtteranceEditEntity) = utterances.getValue(edit.utteranceId).originalText.let { original ->
        TextChange(place(edit), edit.previous.text ?: original, edit.new.text ?: original)
    }
    return edits.mapNotNull { edit ->
        val lines = said[edit.id].orEmpty()
        val label = labels[edit.id]?.firstOrNull()
        val change = when (edit.kind) {
            EditKind.TEXT -> lines.firstOrNull()?.let { EditChange.Text(text(it)) }
            EditKind.DICTIONARY -> EditChange.Terms(lines.map(::text))
            EditKind.WORD_REVERT -> EditChange.Reverted(lines.map(::text))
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
