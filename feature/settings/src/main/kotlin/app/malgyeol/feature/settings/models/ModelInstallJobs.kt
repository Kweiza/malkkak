package app.malgyeol.feature.settings.models

import android.annotation.SuppressLint
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import app.malgyeol.core.modelmanager.InstallJobs
import app.malgyeol.core.modelmanager.InstallRequest
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.feature.settings.AppEdition
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 설치를 시스템의 작업으로 맡긴다. 앱이 죽으면 시스템이 다시 띄워 이어 간다.
 *
 * 내려받기는 사용자가 시작한 데이터 전송(UIDT)이라 시간 제한이 없다. WorkManager 를 쓰지 않는 까닭은
 * 그 라이브러리가 offline 판에도 네트워크 상태 권한을 끼워 넣기 때문이다.
 */
@Singleton
class ModelInstallJobs internal constructor(
    private val context: Context,
    private val edition: AppEdition,
    private val scheduler: JobScheduler,
) : InstallJobs {
    @Inject constructor(@ApplicationContext context: Context, edition: AppEdition) :
        this(context, edition, context.getSystemService(JobScheduler::class.java).forNamespace("models"))

    // 내려받기에 드는 권한은 online 판의 manifest 에만 있다. offline 판은 여기서 거절한다.
    @SuppressLint("MissingPermission")
    override fun start(request: InstallRequest): Boolean = when (request) {
        // 예상 크기는 적지 않는다. 느린 연결에서 시스템이 「너무 오래 걸린다」고 보고 아예 시작하지 않을 수 있다.
        is InstallRequest.Download -> edition.canUseNetwork && schedule(request) {
            setUserInitiated(true)
            if (request.wifiOnly) setRequiredNetwork(WIFI_NETWORK) else setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            setPersisted(true)
            // 기본값은 끊길 때마다 두 배씩 쉬어, 몇 번 끊기면 연결이 돌아와도 몇 시간을 기다린다.
            setBackoffCriteria(RETRY_MILLIS, JobInfo.BACKOFF_POLICY_LINEAR)
        }
        // 빠른 작업의 몫을 다 썼으면 보통 작업으로 맡긴다.
        is InstallRequest.LocalFile -> schedule(request) { setExpedited(true) } || schedule(request) {}
    }

    private fun schedule(request: InstallRequest, conditions: JobInfo.Builder.() -> Unit): Boolean {
        val job = JobInfo.Builder(request.id.jobId, ComponentName(context, ModelInstallService::class.java))
            .setExtras(request.toExtras())
            .apply(conditions)
            .build()
        return scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
    }

    override fun cancel(id: ModelId) = scheduler.cancel(id.jobId)

    /** 할 수 없게 된 작업은 시스템의 목록에서도 거둔다. 그러면 받다 멈춘 모델로 보이고, 파일로 이어서 설치할 수 있다. */
    override fun scheduled(id: ModelId): InstallRequest? {
        val job = scheduler.getPendingJob(id.jobId) ?: return null
        return requestIn(job.extras) ?: null.also { cancel(id) }
    }

    /**
     * 시스템이 들고 있던 작업의 부탁. 이 앱이 할 수 없는 것이면 null.
     *
     * 작업은 앱을 덮어 깔아도 남는다. online 으로 받는 도중에 offline 을 깔면 인터넷 권한 없이 내려받기가 불려 온다.
     */
    fun requestIn(extras: PersistableBundle): InstallRequest? =
        extras.toInstallRequest()?.takeIf { it is InstallRequest.LocalFile || edition.canUseNetwork }
}

/** 시스템에 저장되는 번호라 차례가 바뀌어도 같아야 한다. */
private val ModelId.jobId: Int
    get() = when (this) {
        ModelId.ASR_F16 -> 1
        ModelId.ASR_Q8 -> 2
        ModelId.DIARIZATION -> 3
        ModelId.NPU_ENCODER -> 4
    }

/**
 * 시스템이 받아 주는 가장 짧은 값.
 *
 * 쉬는 동안 휴대폰을 껐다 켜면 시스템이 작업을 잃어버린다(Android 17 에서 봄). 쉬는 시간이 짧을수록 그럴 일이 적다.
 */
private const val RETRY_MILLIS = 10_000L

private const val MODEL = "model"
private const val WIFI_ONLY = "wifi_only"
private const val URI = "uri"

private fun InstallRequest.toExtras() = PersistableBundle().apply {
    putString(MODEL, id.key)
    when (val request = this@toExtras) {
        is InstallRequest.Download -> putBoolean(WIFI_ONLY, request.wifiOnly)
        is InstallRequest.LocalFile -> putString(URI, request.uri)
    }
}

/** 앱을 올린 뒤 없어진 모델의 작업이면 null. */
private fun PersistableBundle.toInstallRequest(): InstallRequest? {
    val id = ModelId.entries.firstOrNull { it.key == getString(MODEL) } ?: return null
    return getString(URI)?.let { InstallRequest.LocalFile(id, it) } ?: InstallRequest.Download(id, getBoolean(WIFI_ONLY, true))
}
