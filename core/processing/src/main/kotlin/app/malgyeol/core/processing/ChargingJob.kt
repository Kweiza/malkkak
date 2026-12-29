package app.malgyeol.core.processing

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.model.PauseReason
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 충전기를 기다리는 녹음이 있을 때, 꽂으면 깨워 달라고 해 둔다. */
interface ChargerWait {
    fun schedule()
}

internal class ChargingSchedule @Inject constructor(@param:ApplicationContext private val context: Context) : ChargerWait {
    /** 이미 맡겨 둔 것이 있으면 그대로 둔다. 같은 번호로 다시 맡기면 돌던 것이 멈춘다. */
    override fun schedule() {
        val scheduler = context.getSystemService(JobScheduler::class.java).forNamespace("processing")
        if (scheduler.getPendingJob(JOB_ID) != null) return
        scheduler.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(context, ChargingJob::class.java))
                .setRequiresCharging(true)
                .setPersisted(true)
                .build(),
        )
    }

    private companion object {
        const val JOB_ID = 1
    }
}

/**
 * 충전하는 동안 [PauseReason.CHARGER] 로 미뤄 둔 녹음을 하나씩 처리한다.
 *
 * 앱이 뒤에 있으면 포그라운드 서비스를 시작할 수 없어 작업 안에서 바로 돌린다. 시스템은 한 번에 10분쯤 돌게 해 주고
 * 멈추라고 한다. 조각마다 저장하므로 다시 불릴 때 이어서 한다.
 */
@AndroidEntryPoint
class ChargingJob : JobService() {
    @Inject lateinit var processor: RecordingProcessor
    @Inject lateinit var repository: ProcessingRepository
    @Inject lateinit var notifications: ProcessingNotification
    @Inject lateinit var edits: EditRunner
    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    private var worker: Job? = null

    /** 지금 하고 있는 녹음. 끝까지 갔으면 null. */
    @Volatile private var current: String? = null

    override fun onStartJob(params: JobParameters): Boolean {
        setNotification(params, ProcessingNotification.JOB_ID, notifications.build(null), JOB_END_NOTIFICATION_POLICY_REMOVE)
        worker = scope.launch {
            val progress = launch { notifications.follow(repository.observeStatuses(), ProcessingNotification.JOB_ID) }
            val handled = mutableSetOf<String>()
            while (true) {
                val next = repository.nextHeld(PauseReason.CHARGER) ?: break
                if (!handled.add(next)) break // 처리기가 다시 미뤘다. 되풀이해도 같다.
                handle(next)
            }
            progress.cancel()
            jobFinished(params, false)
        }
        return true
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
        worker?.cancel()
        if (params.stopReason == JobParameters.STOP_REASON_CONSTRAINT_CHARGING) {
            current?.let { notifications.showSettled(it, Settled.WAITS_FOR_CHARGER) }
        }
        return true
    }
}
