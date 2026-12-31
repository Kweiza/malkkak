package app.malgyeol.core.database.dao

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Transaction
import app.malgyeol.core.database.entity.FolderEntity
import app.malgyeol.core.database.entity.GapEntity
import app.malgyeol.core.database.entity.MarkerEntity
import app.malgyeol.core.database.entity.RecordingEntity
import app.malgyeol.core.database.model.GapKind
import app.malgyeol.core.database.model.MarkerKind
import app.malgyeol.core.database.model.RecordingState
import kotlinx.coroutines.flow.Flow

internal data class FolderWithCount(
    val id: Long,
    val name: String,
    @ColumnInfo(name = "recording_count") val recordingCount: Int,
)

@Dao
internal interface RecordingDao {
    @Insert
    suspend fun insert(recording: RecordingEntity)

    @Query(
        """
        SELECT * FROM recordings
        WHERE trashed_at IS NULL
          AND (:folderId IS NULL OR folder_id = :folderId)
          AND (:favoritesOnly = 0 OR is_favorite = 1)
        ORDER BY
          CASE WHEN :oldestFirst = 1 THEN created_at END ASC,
          CASE WHEN :oldestFirst = 0 THEN created_at END DESC,
          id
        """,
    )
    fun observe(folderId: Long?, favoritesOnly: Boolean, oldestFirst: Boolean): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recordings WHERE id = :id AND trashed_at IS NULL")
    fun observeOne(id: String): Flow<RecordingEntity?>

    /** 휴지통에 있는 것과 지우는 중인 것까지 모두. */
    @Query("SELECT id FROM recordings")
    suspend fun ids(): List<String>

    /** 휴지통에 있는 것과 지우는 중인 것. */
    @Query("SELECT id FROM recordings WHERE trashed_at IS NOT NULL")
    fun observeRemoved(): Flow<List<String>>

    @Query("SELECT * FROM recordings WHERE state = :state AND capture_session IS NOT :session AND trashed_at IS NULL")
    fun observeLeftBy(state: RecordingState, session: String): Flow<List<RecordingEntity>>

    @Query(
        """
        UPDATE recordings
        SET state = 'SAVED', duration_ms = :durationMillis, size_bytes = :sizeBytes,
            is_recovered = :isRecovered, capture_session = NULL
        WHERE id = :id AND state = 'RECORDING'
        """,
    )
    suspend fun markSaved(id: String, durationMillis: Long, sizeBytes: Long, isRecovered: Boolean)

    @Query("UPDATE recordings SET input_name = :inputName, capture_profile = :profile WHERE id = :id")
    suspend fun setInput(id: String, inputName: String?, profile: String)

    @Query("UPDATE recordings SET title = :title WHERE id = :id")
    suspend fun setTitle(id: String, title: String)

    @Query("UPDATE recordings SET is_favorite = :isFavorite WHERE id = :id")
    suspend fun setFavorite(id: String, isFavorite: Boolean)

    @Query("UPDATE recordings SET folder_id = :folderId WHERE id = :id")
    suspend fun setFolder(id: String, folderId: Long?)

    /** 완전히 지우기로 적는다. 되살릴 수 없고 휴지통에도 보이지 않는다. 이미 적혀 있으면 쓰지 않는다. */
    @Query("UPDATE recordings SET state = 'DELETED', trashed_at = COALESCE(trashed_at, 0) WHERE id = :id AND state != 'DELETED'")
    suspend fun condemn(id: String)

    @Query("SELECT id FROM recordings WHERE state = 'DELETED'")
    suspend fun condemned(): List<String>

    @Query("DELETE FROM recordings WHERE id = :id")
    suspend fun delete(id: String)

    /** 녹음이 이미 지워졌으면 아무 일도 하지 않는다. 표본이 없어 버린 녹음에 뒤늦게 닿는 경우다. */
    @Query(
        """
        INSERT INTO markers (recording_id, position_ms, kind, text, created_at)
        SELECT id, :positionMillis, :kind, :text, :now FROM recordings WHERE id = :recordingId
        """,
    )
    suspend fun addMarker(recordingId: String, positionMillis: Long, kind: MarkerKind, text: String?, now: Long)

    /** 같은 메모를 다시 적으면 글만 바뀐다. */
    @Transaction
    suspend fun saveMemo(recordingId: String, positionMillis: Long, startedAt: Long, text: String) {
        if (rewriteMemo(recordingId, startedAt, text) == 0) addMarker(recordingId, positionMillis, MarkerKind.MEMO, text, startedAt)
    }

    @Query("UPDATE markers SET text = :text WHERE recording_id = :recordingId AND kind = 'MEMO' AND created_at = :startedAt")
    suspend fun rewriteMemo(recordingId: String, startedAt: Long, text: String): Int

    @Query("SELECT * FROM markers WHERE recording_id = :recordingId ORDER BY position_ms, id")
    fun observeMarkers(recordingId: String): Flow<List<MarkerEntity>>

    @Query("SELECT COUNT(*) FROM markers WHERE recording_id = :recordingId")
    suspend fun markerCount(recordingId: String): Int

    @Query("DELETE FROM markers WHERE id = :id")
    suspend fun deleteMarker(id: Long)

    /** [addMarker] 와 같은 까닭으로, 지워진 녹음이면 아무 일도 하지 않는다. */
    @Query(
        """
        INSERT INTO recording_gaps (recording_id, position_ms, lost_ms, kind)
        SELECT id, :positionMillis, :lostMillis, :kind FROM recordings WHERE id = :recordingId
        """,
    )
    suspend fun addGap(recordingId: String, positionMillis: Long, lostMillis: Long, kind: GapKind)

    @Query("SELECT * FROM recording_gaps WHERE recording_id = :recordingId ORDER BY position_ms, id")
    fun observeGaps(recordingId: String): Flow<List<GapEntity>>
}

@Dao
internal interface FolderDao {
    @Query(
        """
        SELECT folders.id, folders.name, COUNT(recordings.id) AS recording_count
        FROM folders LEFT JOIN recordings ON recordings.folder_id = folders.id AND recordings.trashed_at IS NULL
        GROUP BY folders.id
        ORDER BY folders.name COLLATE NOCASE
        """,
    )
    fun observe(): Flow<List<FolderWithCount>>

    @Query("SELECT id FROM folders WHERE name = :name")
    suspend fun idOf(name: String): Long?

    @Insert
    suspend fun insert(folder: FolderEntity): Long

    @Query("UPDATE folders SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun delete(id: Long)
}
