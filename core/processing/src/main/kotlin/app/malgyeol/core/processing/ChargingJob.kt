package app.malgyeol.core.processing

import android.app.job.JobParameters
import android.content.Context
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.database.model.PauseReason
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** 충전기를 기다리는 녹음이 있을 때, 꽂으면 깨워 달라고 해 둔다. */
interface ChargerWait {
    fun schedule()
}

internal class ChargingSchedule @Inject constructor(@param:ApplicationContext private val context: Context) : ChargerWait {
    override fun schedule() = context.scheduleOnce(JOB_ID, ChargingJob::class.java) { setRequiresCharging(true) }

    private companion object {
        const val JOB_ID = 1
    }
}

/** 충전하는 동안 [PauseReason.CHARGER] 로 미뤄 둔 녹음을 하나씩 처리한다. */
@AndroidEntryPoint
class ChargingJob : ProcessingJob() {
    @Inject lateinit var edits: EditRunner

    /** 지금 하고 있는 녹음. 끝까지 갔으면 null. */
    @Volatile private var current: String? = null

    override suspend fun work() {
        val handled = mutableSetOf<String>()
        while (true) {
            val next = repository.nextHeld(PauseReason.CHARGER) ?: break
            if (!handled.add(next)) break // 처리기가 다시 미뤘다. 되풀이해도 같다.
            handle(next)
        }
    }

    private suspend fun handle(recordingId: String) {
        current = recordingId
        try {
            edits.quietly { repository.resume(recordingId, System.currentTimeMillis()) } ?: return
            processor.drain(notifications::showSettled)
            current = null
        } finally {
            // 충전기를 뺐거나 시간이 다 됐다. 다음에 꽂을 때 저장한 자리부터 잇는다.
            if (current != null) withContext(NonCancellable) {
                edits.quietly { repository.hold(recordingId, PauseReason.CHARGER, System.currentTimeMillis()) }
            }
        }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        if (params.stopReason == JobParameters.STOP_REASON_CONSTRAINT_CHARGING) {
            current?.let { notifications.showSettled(it, Settled.WAITS_FOR_CHARGER) }
        }
        return super.onStopJob(params)
    }
}
