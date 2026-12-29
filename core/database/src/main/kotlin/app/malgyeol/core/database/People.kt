package app.malgyeol.core.database

import app.malgyeol.core.database.entity.SpeakerEntity
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.Speaker

/** 한 녹음의 화자. [rows] 는 id 순서다. */
internal class People(rows: List<SpeakerEntity>, private val followsMerges: Boolean) {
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

    /**
     * 줄 하나를 누가 말했나.
     *
     * @param isGuess 모델이 골랐는데 근거가 약하다.
     */
    fun whoSaid(id: Long?, isGuess: Boolean): LineSpeaker {
        val speaker = get(id) ?: return LineSpeaker.Unknown
        return if (isGuess) LineSpeaker.Likely(speaker) else LineSpeaker.Known(speaker)
    }

    /**
     * 모델이 찾은 화자는 언제나, 사람이 만든 화자는 누구든 그 화자일 때만 보인다. 만들었다 되돌린 화자를 숨긴다.
     *
     * @param used 줄에 붙은 화자. 합치기를 따라가지 않은 id 여도 된다.
     */
    fun shown(used: Collection<Long>): List<Speaker> {
        val present = used.mapNotNullTo(HashSet()) { get(it)?.id }
        return rowById.values
            .filter { if (followsMerges) it.label.mergedInto == null && (it.slot != null || it.id in present) else it.slot != null }
            .mapNotNull { speakerById[it.id] }
    }

    fun merged(): Map<Long, List<Speaker>> =
        if (!followsMerges) emptyMap()
        else rowById.values.filter { it.label.mergedInto != null }
            .groupBy({ checkNotNull(get(it.id)).id }, { speakerById.getValue(it.id) })
}
