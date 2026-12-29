package app.malgyeol.core.database

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.malgyeol.core.common.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 앱을 열지 않아도 날짜가 지난 녹음을 지우도록 깨워 달라고 해 둔다. */
fun interface TrashAlarm {
    /** [millis] 뒤에 깨운다. 앞서 맡긴 것은 없어진다. null 이면 깨울 일이 없다. */
    fun set(millis: Long?)
}

internal class TrashSchedule(private val context: Context, private val scheduler: JobScheduler) : TrashAlarm {
    @Inject constructor(@ApplicationContext context: Context) :
        this(context, context.getSystemService(JobScheduler::class.java).forNamespace("trash"))

    override fun set(millis: Long?) {
        if (millis == null) return scheduler.cancel(JOB_ID)
        scheduler.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(context, TrashJob::class.java))
                .setMinimumLatency(millis)
                .setPersisted(true)
                .build(),
        )
    }

    private companion object {
        const val JOB_ID = 1
    }
}

/** 날짜가 지났는지는 [Trash] 가 제 시계로 다시 본다. 시스템이 일찍 깨웠으면 지우지 않고 다시 맡긴다. */
@AndroidEntryPoint
class TrashJob : JobService() {
    @Inject lateinit var trash: Trash
    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            val isDone = trash.deleteExpired()
            jobFinished(params, /* wantsReschedule = */ !isDone)
        }
        return true
    }

    /** 다음 것을 맡기면 시스템이 지금 것을 멈춘다. 어디서 멈추든 적어 둔 데서부터 이어 지운다. */
    override fun onStopJob(params: JobParameters): Boolean = true
}
