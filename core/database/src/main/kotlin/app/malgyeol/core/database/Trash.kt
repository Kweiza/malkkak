package app.malgyeol.core.database

import android.database.SQLException
import android.util.Log
import androidx.room3.withWriteTransaction
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.model.TrashedRecording
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * 지운 녹음을 [KEPT_DAYS] 일 동안 두는 곳.
 *
 * 넣기와 되살리기는 행에 적는 것으로 끝난다. 파일도 딸린 기록도 제자리에 그대로 있다. 돌고 있던 전사, 재생, 녹음은
 * 저마다 자기 녹음을 보다가 휴지통에 들어가면 스스로 멈춘다.
 *
 * 완전히 지우기, 비우기, 날짜가 지난 것 지우기는 모두 「지우기로 함」을 먼저 적고 [RecordingRepository.finishDeleting]
 * 하나로 지운다.
 */
@Singleton
class Trash @Inject constructor(
    private val database: MalgyeolDatabase,
    private val repository: RecordingRepository,
    private val files: RecordingFiles,
    private val clock: DeviceClock,
    private val alarm: TrashAlarm,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val trash = database.trash()

    /** 나중에 넣은 것이 먼저다. */
    fun observe(): Flow<List<TrashedRecording>> = trash.observe().map { rows ->
        val now = passed()
        rows.map { TrashedRecording(it.toModel(), daysLeft(checkNotNull(it.trashedAt), now), files.size(it.id)) }
    }.flowOn(io)

    fun observeCount(): Flow<Int> = trash.observeCount()

    /** 하던 전사는 저장한 자리에서 멈춘다. 되살리면 거기서 이을 수 있다. */
    suspend fun put(id: String) = changing {
        val now = now()
        database.withWriteTransaction {
            if (trash.put(id, now) > 0) database.processing().cancel(id, System.currentTimeMillis())
        }
    }

    /**
     * 넣을 때 있던 폴더로 돌아간다. 그 사이 폴더가 없어졌으면 폴더 없이 돌아온다.
     *
     * @return 되살렸으면 true. 그 사이 완전히 지워졌으면 false.
     */
    suspend fun restore(id: String): Boolean = changing { trash.restore(id) > 0 }

    suspend fun delete(id: String) = changing {
        trash.condemn(id)
        repository.finishDeleting()
    }

    suspend fun empty() = changing {
        trash.condemn(since = Long.MAX_VALUE)
        repository.finishDeleting()
    }

    /**
     * 날짜가 지난 것을 지운다. 앱이 뜰 때마다 부르므로 저장공간이 꽉 차 DB 에 적지 못해도 앱을 멈추지 않는다.
     *
     * @return 적지 못했으면 false. 지우던 것은 다음에 이어 지운다.
     */
    suspend fun deleteExpired(): Boolean = try {
        changing {
            trash.condemn(since = now() - KEPT_MILLIS)
            repository.finishDeleting()
        }
        true
    } catch (e: SQLException) {
        Log.w(TAG, "날짜가 지난 녹음을 지우지 못했다: ${e.withoutMessage()}")
        false
    }

    /** 휴지통이 달라졌으니 다음에 지울 때도 다시 맡긴다. */
    private suspend fun <T> changing(change: suspend () -> T): T = withContext(io) {
        change().also { alarm.set(trash.oldest()?.let { (it + KEPT_MILLIS - passed()).coerceAtLeast(0) }) }
    }

    /** 보기만 할 때 쓴다. 적지 않으므로 저장공간이 꽉 차 있어도 된다. */
    private suspend fun passed(): Long = trash.time(clock.read()).millis

    private suspend fun now(): Long = trash.advance(clock.read())

    companion object {
        const val KEPT_DAYS = 30
        private const val TAG = "Trash"
        internal val KEPT_MILLIS = KEPT_DAYS.days.inWholeMilliseconds
    }
}

/** 마지막 하루가 다 갈 때까지 1 이다. */
internal fun daysLeft(trashedAt: Long, now: Long): Int {
    val day = 1.days.inWholeMilliseconds
    return ((trashedAt + Trash.KEPT_MILLIS - now + day - 1) / day).toInt().coerceIn(1, Trash.KEPT_DAYS)
}
