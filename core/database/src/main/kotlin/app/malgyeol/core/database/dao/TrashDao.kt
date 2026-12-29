package app.malgyeol.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import app.malgyeol.core.database.ClockReading
import app.malgyeol.core.database.TrashTime
import app.malgyeol.core.database.entity.RecordingEntity
import app.malgyeol.core.database.entity.TrashClockEntity
import kotlinx.coroutines.flow.Flow

/** 휴지통에 든 녹음과 휴지통의 시계. 완전히 지우기로 한 것(`DELETED`)은 이미 휴지통에 없는 것이다. */
@Dao
internal interface TrashDao {
    // ---- 녹음 ----

    /** 나중에 넣은 것이 먼저다. */
    @Query("SELECT * FROM recordings WHERE trashed_at IS NOT NULL AND state != 'DELETED' ORDER BY trashed_at DESC, id")
    fun observe(): Flow<List<RecordingEntity>>

    @Query("SELECT COUNT(*) FROM recordings WHERE trashed_at IS NOT NULL AND state != 'DELETED'")
    fun observeCount(): Flow<Int>

    @Query("SELECT MIN(trashed_at) FROM recordings WHERE trashed_at IS NOT NULL AND state != 'DELETED'")
    suspend fun oldest(): Long?

    @Query("UPDATE recordings SET trashed_at = :now WHERE id = :id AND trashed_at IS NULL")
    suspend fun put(id: String, now: Long): Int

    @Query("UPDATE recordings SET trashed_at = NULL WHERE id = :id AND trashed_at IS NOT NULL AND state != 'DELETED'")
    suspend fun restore(id: String): Int

    /** 완전히 지우기로 적는다. 그 사이 되살린 것은 그대로 둔다. */
    @Query("UPDATE recordings SET state = 'DELETED' WHERE id = :id AND trashed_at IS NOT NULL")
    suspend fun condemn(id: String)

    /** [since] 까지 넣은 것을 모두 완전히 지우기로 적는다. */
    @Query("UPDATE recordings SET state = 'DELETED' WHERE trashed_at <= :since")
    suspend fun condemn(since: Long)

    // ---- 시계 ----

    /** 지금까지 흐른 시간. 적어 두지 않으므로 보기만 하는 데 쓴다. */
    suspend fun time(reading: ClockReading): TrashTime = clock()?.toTime()?.at(reading) ?: TrashTime(0, reading)

    /** 지금까지 흐른 시간을 세고 적어 둔다. */
    @Transaction
    suspend fun advance(reading: ClockReading): Long = time(reading).also { save(it.toEntity()) }.millis

    @Query("SELECT * FROM trash_clock")
    suspend fun clock(): TrashClockEntity?

    @Upsert
    suspend fun save(clock: TrashClockEntity)
}

private fun TrashClockEntity.toTime() = TrashTime(millis, ClockReading(boot, elapsedMillis, networkMillis))

private fun TrashTime.toEntity() = TrashClockEntity(
    millis = millis, boot = reading.boot, elapsedMillis = reading.elapsedMillis, networkMillis = reading.networkMillis,
)
