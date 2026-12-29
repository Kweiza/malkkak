package app.malgyeol.core.database

import app.malgyeol.core.common.text.tidy
import app.malgyeol.core.database.dao.EditDao
import app.malgyeol.core.database.entity.Correction
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.model.EditKind
import app.malgyeol.core.database.model.LineSplit
import app.malgyeol.core.database.model.SpeakerPick
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.database.model.UndoResult
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 전사 결과를 고치는 창구. 모델이 낸 것은 바꾸지 않고 교정본에만 적는다.
 *
 * 고치기는 모두 기록에 남고, 돌려준 id 로 [undo] 할 수 있다. 달라진 것이 없으면 기록하지 않고 null 을 돌려준다.
 */
@Singleton
class TranscriptEditor @Inject constructor(database: MalgyeolDatabase) {
    private val dao: EditDao = database.edits()

    /** [text] 가 null 이면 원문으로 되돌린다. 비어 있으면 줄을 지운 것으로 본다. */
    suspend fun setText(lineId: Long, text: String?, now: Long): Long? =
        dao.correct(EditKind.TEXT, listOf(lineId), now) { it.withText(text) }

    /** 용어를 바꾼 글을 한꺼번에 적는다. 고르는 사이에 글이 바뀐 줄은 건너뛴다. */
    suspend fun replaceTerms(changes: List<TextChange>, now: Long): Long? {
        val byLine = changes.associateBy { it.line.lineId }
        return dao.correct(EditKind.DICTIONARY, byLine.keys, now) { row ->
            val change = byLine.getValue(row.id)
            if ((row.correction.text ?: dao.originalText(row)) == change.before) row.withText(change.after) else row.correction
        }
    }

    /** 원문과 같은 글이면 고치지 않은 것으로 둔다. */
    private suspend fun UtteranceEntity.withText(text: String?): Correction =
        correction.copy(text = text?.tidy()?.takeIf { it != dao.originalText(this) })

    suspend fun setSpeaker(lineIds: Collection<Long>, pick: SpeakerPick, now: Long): Long? {
        var created: Long? = null
        return dao.correct(EditKind.SPEAKER, lineIds, now) { row ->
            when (pick) {
                is SpeakerPick.Existing -> row.correction.copy(isSpeakerSet = true, speakerId = pick.speakerId)
                SpeakerPick.New -> {
                    val speaker = created ?: dao.newSpeaker(row.runId).also { created = it }
                    row.correction.copy(isSpeakerSet = true, speakerId = speaker)
                }
                SpeakerPick.Unknown -> row.correction.copy(isSpeakerSet = true, speakerId = null)
                SpeakerPick.ByModel -> row.correction.copy(isSpeakerSet = false, speakerId = null)
            }
        }
    }

    /** 줄 하나를 둘로 나눈다. 나눈 줄마다 화자를 따로 정할 수 있다. */
    suspend fun split(lineId: Long, at: LineSplit, now: Long): Long? {
        val first = dao.utterance(lineId)?.firstWord ?: return null
        return dao.split(lineId, first + at.wordIndex, at.firstText.tidy(), at.secondText.tidy(), now)
    }

    /** 빈 이름이면 이름을 없애고 「화자 N」으로 돌아간다. */
    suspend fun renameSpeaker(speakerId: Long, name: String, now: Long): Long? =
        dao.relabel(EditKind.RENAME, speakerId, now) { it.label.copy(name = name.tidy().ifEmpty { null }) }

    /** [from] 의 말을 모두 [into] 의 말로 본다. */
    suspend fun mergeSpeakers(from: Long, into: Long, now: Long): Long? = dao.relabel(EditKind.MERGE, from, now) { speaker ->
        val target = dao.root(into)
        if (target == from) speaker.label else speaker.label.copy(mergedInto = target)
    }

    suspend fun unmergeSpeaker(speakerId: Long, now: Long): Long? =
        dao.relabel(EditKind.UNMERGE, speakerId, now) { it.label.copy(mergedInto = null) }

    suspend fun undo(editId: Long, now: Long): UndoResult = dao.undo(editId, now)
}
