package app.malgyeol.core.processing

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.database.ProcessingRepository
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 처리기를 시스템의 작업 안에서 돌린다. 앱이 뒤에 있으면 포그라운드 서비스([ProcessingService])를 시작할 수 없어서다.
 *
 * 시스템은 한 번에 10분쯤 돌게 해 주고 멈추라고 한다. 조각마다 저장하므로 다시 불릴 때 이어서 한다.
 */
abstract class ProcessingJob : JobService() {
    @Inject lateinit var processor: RecordingProcessor
    @Inject lateinit var repository: ProcessingRepository
    @Inject lateinit var notifications: ProcessingNotification
    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    private var worker: Job? = null

    /** 할 것이 없을 때까지 돌린다. 시스템이 멈추라고 하면 취소된다. */
    protected abstract suspend fun work()

    override fun onStartJob(params: JobParameters): Boolean {
        setNotification(params, ProcessingNotification.JOB_ID, notifications.build(null), JOB_END_NOTIFICATION_POLICY_REMOVE)
        worker = scope.launch {
            val progress = launch { notifications.follow(repository.observeStatuses(), ProcessingNotification.JOB_ID) }
            work()
            progress.cancel()
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        worker?.cancel()
        return true
    }
}

/** [job] 을 [id] 로 맡긴다. 이미 맡겨 둔 것이 있으면 그대로 둔다. 같은 번호로 다시 맡기면 돌던 것이 멈춘다. 휴대폰을 다시 켜도 남는다. */
internal fun Context.scheduleOnce(id: Int, job: Class<out ProcessingJob>, condition: JobInfo.Builder.() -> Unit = {}) {
    val scheduler = getSystemService(JobScheduler::class.java).forNamespace("processing")
    if (scheduler.getPendingJob(id) != null) return
    scheduler.schedule(
        JobInfo.Builder(id, ComponentName(this, job)).apply(condition).setPersisted(true)
            // 시간이 다 되어 멈춘 것도 실패로 친다. 처음 값대로면 긴 녹음은 다시 불릴 때까지 기다리는 시간이 매번 두 배가 된다.
            .setBackoffCriteria(JobInfo.DEFAULT_INITIAL_BACKOFF_MILLIS, JobInfo.BACKOFF_POLICY_LINEAR)
            .build(),
    )
}
