package app.malgyeol.core.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Embedded
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import app.malgyeol.core.database.model.EditKind

/**
 * 고치기 한 번. 여러 발화를 한꺼번에 바꿀 수 있고, 되돌릴 때도 한꺼번에 되돌린다.
 *
 * 바꾼 것은 [UtteranceEditEntity] 와 [SpeakerEditEntity] 에 앞뒤 값으로 남는다. 지우지 않으므로 누가 무엇을 바꿨는지 언제나 볼 수 있다.
 */
@Entity(
    tableName = "edits",
    foreignKeys = [
        ForeignKey(
            entity = ProcessingRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["run_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("run_id")],
)
data class EditEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** 전사 처리의 id. */
    @ColumnInfo(name = "run_id") val runId: Long,
    val kind: EditKind,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    /** 되돌린 때. null 이면 되돌리지 않았다. */
    @ColumnInfo(name = "undone_at") val undoneAt: Long? = null,
)

/** [EditKind.SPLIT] 이면 앞뒤가 같고, 나눈 발화가 [utteranceId] 다. */
@Entity(
    tableName = "utterance_edits",
    foreignKeys = [
        ForeignKey(
            entity = EditEntity::class,
            parentColumns = ["id"],
            childColumns = ["edit_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = UtteranceEntity::class,
            parentColumns = ["id"],
            childColumns = ["utterance_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("edit_id"), Index("utterance_id")],
)
data class UtteranceEditEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "edit_id") val editId: Long,
    @ColumnInfo(name = "utterance_id") val utteranceId: Long,
    @Embedded(prefix = "previous_") val previous: Correction,
    @Embedded(prefix = "new_") val new: Correction,
)

@Entity(
    tableName = "speaker_edits",
    foreignKeys = [
        ForeignKey(
            entity = EditEntity::class,
            parentColumns = ["id"],
            childColumns = ["edit_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SpeakerEntity::class,
            parentColumns = ["id"],
            childColumns = ["speaker_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("edit_id"), Index("speaker_id")],
)
data class SpeakerEditEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "edit_id") val editId: Long,
    @ColumnInfo(name = "speaker_id") val speakerId: Long,
    @Embedded(prefix = "previous_") val previous: SpeakerLabel,
    @Embedded(prefix = "new_") val new: SpeakerLabel,
)
