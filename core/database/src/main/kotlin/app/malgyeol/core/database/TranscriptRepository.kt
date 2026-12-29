package app.malgyeol.core.database

import app.malgyeol.core.database.dao.TranscriptSnapshot
import app.malgyeol.core.database.dao.WordRow
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.model.EditSource
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.LineWord
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.Transcript
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.inference.SpeechAudio
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** 전사 결과를 보고 고치는 창구. */
@Singleton
class TranscriptRepository @Inject constructor(private val database: MalgyeolDatabase) {
    private val dao = database.transcripts()

    /** 처리하는 동안에도 조각이 저장될 때마다 새로 나온다. */
    fun observe(recordingId: String): Flow<Transcript> = database.invalidationTracker.createFlow(*TABLES)
        .conflate()
        .map { dao.snapshot(recordingId).toTranscript() }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    /** [text] 가 null 이면 원문으로 되돌린다. 원문은 언제나 남아 있다. */
    suspend fun editUtterance(utteranceId: Long, text: String?, source: EditSource, now: Long) =
        dao.editUtterance(utteranceId, text, source, now)

    private companion object {
        val TABLES = arrayOf("transcript_pieces", "words", "word_speakers", "speakers", "utterances")
    }
}

internal fun TranscriptSnapshot.toTranscript(): Transcript {
    val people = speakers.mapIndexed { i, row -> row.id to Speaker(row.id, number = i + 1, row.name) }.toMap()
    val lines = if (utterances.isEmpty()) unattributedLines() else utterances.map { line(it, people) }
    return Transcript(lines, people.values.toList())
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
            words = said.map(WordRow::toLineWord),
            isFailed = piece.isFailed,
        )
    }
}

private fun TranscriptSnapshot.line(row: UtteranceEntity, people: Map<Long, Speaker>): TranscriptLine {
    val untimed = row.piece?.let(pieces::get)
    val said = if (row.firstWord != null && row.lastWord != null) words.subList(row.firstWord, row.lastWord + 1) else emptyList()
    val speaker = row.speakerId?.let(people::get)
    val original = untimed?.text?.trim() ?: said.joinToString(" ") { it.text }
    return TranscriptLine(
        id = row.id,
        startMillis = row.startMillis,
        endMillis = row.endMillis,
        speaker = when {
            speaker == null -> LineSpeaker.Unknown
            said.all { it.isUncertain == true } -> LineSpeaker.Likely(speaker)
            else -> LineSpeaker.Known(speaker)
        },
        text = row.editedText ?: original,
        originalText = original,
        words = said.map(WordRow::toLineWord),
        isFailed = untimed?.isFailed == true && row.editedText == null,
    )
}

private fun WordRow.toLineWord() = LineWord(text, startMillis, endMillis, isUncertain == true, isOverlapped == true)
