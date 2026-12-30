package app.malgyeol.feature.settings.models

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Network
import app.malgyeol.core.modelmanager.InstallResult
import app.malgyeol.core.modelmanager.ModelManager
import app.malgyeol.core.modelmanager.catalog.ModelId
import dagger.hilt.android.AndroidEntryPoint
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch

/** 시스템이 설치 작업을 돌리는 자리. 설치 자체는 [ModelManager] 가 한다. */
@AndroidEntryPoint
class ModelInstallService : JobService() {
    @Inject lateinit var manager: ModelManager
    @Inject lateinit var jobs: ModelInstallJobs
    @Inject lateinit var notifications: ModelNotification

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = mutableMapOf<Int, Job>()

    /** 도중에 Wi-Fi 가 바뀌면 시스템이 새 네트워크를 알려 준다. 그 뒤의 연결은 새 것으로 연다. */
    private val networks = ConcurrentHashMap<Int, Network>()

    override fun onStartJob(params: JobParameters): Boolean {
        val request = jobs.requestIn(params.extras) ?: return false
        params.network?.let { networks[params.jobId] = it }
        running[params.jobId] = scope.launch {
            val progress = if (params.isUserInitiatedJob) launch { showProgress(params, request.id) } else null
            val result = manager.run(request) { url ->
                (networks[params.jobId]?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
            }
            progress?.cancel()
            running -= params.jobId
            if (result.isFinal) notifications.showResult(request.id, result)
            jobFinished(params, result == InstallResult.TryLater)
        }
        return true
    }

    private val InstallResult.isFinal get() = this == InstallResult.Installed || this is InstallResult.Failed

    /** 이 알림이 있어야 시스템이 사용자가 시작한 전송으로 쳐 준다. 작업이 끝나면 시스템이 거둔다. */
    private suspend fun showProgress(params: JobParameters, id: ModelId) {
        fun show(notification: android.app.Notification) =
            setNotification(params, notifications.progressId(id), notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
        show(notifications.progress(id, activity = null))
        manager.statuses.mapNotNull { all -> all?.first { it.spec.id == id }?.activity }
            .distinctUntilChanged().conflate()
            .collect {
                show(notifications.progress(id, it))
                delay(NOTIFICATION_INTERVAL_MILLIS)
            }
    }

    override fun onNetworkChanged(params: JobParameters) {
        params.network?.let { networks[params.jobId] = it }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        // 조건이 다시 맞으면 이어 간다. 사용자가 멈춘 작업은 이미 취소되어 돌아오지 않는다.
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val NOTIFICATION_INTERVAL_MILLIS = 1_000L
    }
}

/** 알림의 「멈추기」. */
@AndroidEntryPoint
class ModelPauseReceiver : BroadcastReceiver() {
    @Inject lateinit var manager: ModelManager

    override fun onReceive(context: Context, intent: Intent) {
        ModelId.entries.firstOrNull { it.key == intent.action }?.let(manager::pause)
    }
}
