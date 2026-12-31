package app.malgyeol.core.processing

import android.app.job.JobParameters
import android.content.Context
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** 줄이 섰는데 앱이 뒤에 있어 [ProcessingService] 를 시작할 수 없을 때, 줄을 시스템의 작업에 맡긴다. */
interface QueueHandover {
    fun schedule()
}

internal class QueueSchedule @Inject constructor(@param:ApplicationContext private val context: Context) : QueueHandover {
    override fun schedule() = context.scheduleOnce(JOB_ID, QueueJob::class.java)

    private companion object {
        const val JOB_ID = 2
    }
}

/** 화면이 없는 사이에 선 줄을 비운다. 그새 앱을 열어 서비스가 비웠으면 할 것이 없어 바로 끝난다. */
@AndroidEntryPoint
class QueueJob : ProcessingJob() {
    override suspend fun work() {
        processor.drain(notifications::showSettled)
    }

    /** 그새 앱을 열어 보고 있으면 서비스가 바로 이어받는다. 아니면 시스템이 다시 부른다. */
    override fun onStopJob(params: JobParameters): Boolean {
        super.onStopJob(params)
        return !ProcessingService.start(this)
    }
}
