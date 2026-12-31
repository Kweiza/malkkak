package app.malgyeol.core.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import app.malgyeol.core.database.model.GapKind
import app.malgyeol.core.database.model.MarkerKind
import app.malgyeol.core.database.model.RecordingState

@Entity(tableName = "folders", indices = [Index("name", unique = true)])
data class FolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/**
 * 녹음 하나. id 는 디스크의 폴더 이름과 같다.
 *
 * 행은 마이크를 열기 전에 [RecordingState.RECORDING] 으로 먼저 들어간다. 앱이 죽으면 그대로 남아
 * 다음 실행의 복구 대상이 된다. [captureSession] 은 그 녹음을 하던 프로세스의 표식이다.
 */
@Entity(
    tableName = "recordings",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folder_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index("folder_id"), Index("created_at"), Index("state")],
)
data class RecordingEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "duration_ms") val durationMillis: Long = 0,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long = 0,
    val state: RecordingState,
    @ColumnInfo(name = "capture_session") val captureSession: String?,
    @ColumnInfo(name = "is_recovered") val isRecovered: Boolean = false,
    @ColumnInfo(name = "is_favorite") val isFavorite: Boolean = false,
    @ColumnInfo(name = "folder_id") val folderId: Long? = null,
    @ColumnInfo(name = "sample_rate") val sampleRateHz: Int,
    val channels: Int,
    @ColumnInfo(name = "input_name") val inputName: String? = null,
    /** 실제로 적용된 입력 종류와 소리 처리. 정확도를 견줄 때 근거로 쓴다. */
    @ColumnInfo(name = "capture_profile") val captureProfile: String? = null,
    /** 휴지통에 넣은 때. 벽시계가 아니라 [TrashClockEntity] 가 센 시간이다. 휴지통에 없으면 null. */
    @ColumnInfo(name = "trashed_at") val trashedAt: Long? = null,
)

/**
 * 휴지통에서 흐른 시간. 한 줄뿐이다. 세는 법은 `TrashTime` 에 있다.
 *
 * @property millis 처음 센 때부터 지금까지.
 * @property boot 마지막으로 센 때 이 휴대폰을 켠 횟수. 나머지 둘도 그때의 값이다.
 */
@Entity(tableName = "trash_clock")
data class TrashClockEntity(
    @PrimaryKey val id: Int = 0,
    val millis: Long,
    val boot: Int,
    @ColumnInfo(name = "elapsed_ms") val elapsedMillis: Long,
    @ColumnInfo(name = "network_ms") val networkMillis: Long?,
)

/** 북마크와 메모. 둘 다 시간축의 한 점이고, 메모에만 글이 있다. */
@Entity(
    tableName = "markers",
    foreignKeys = [
        ForeignKey(
            entity = RecordingEntity::class,
            parentColumns = ["id"],
            childColumns = ["recording_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("recording_id", "position_ms")],
)
data class MarkerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "recording_id") val recordingId: String,
    @ColumnInfo(name = "position_ms") val positionMillis: Long,
    val kind: MarkerKind,
    val text: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** 녹음이 비어 있는 곳. 파일에는 이 시간이 들어 있지 않다. */
@Entity(
    tableName = "recording_gaps",
    foreignKeys = [
        ForeignKey(
            entity = RecordingEntity::class,
            parentColumns = ["id"],
            childColumns = ["recording_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("recording_id", "position_ms")],
)
data class GapEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "recording_id") val recordingId: String,
    @ColumnInfo(name = "position_ms") val positionMillis: Long,
    @ColumnInfo(name = "lost_ms") val lostMillis: Long,
    val kind: GapKind,
)
