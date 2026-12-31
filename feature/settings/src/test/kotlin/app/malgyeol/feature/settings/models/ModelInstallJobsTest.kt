package app.malgyeol.feature.settings.models

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED
import android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED
import android.net.NetworkCapabilities.TRANSPORT_CELLULAR
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import app.malgyeol.core.modelmanager.InstallRequest
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.feature.settings.AppEdition
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** 시스템의 작업 목록은 앱보다 오래 산다. 앱이 다시 뜨거나 다른 판으로 바뀐 뒤에 무엇을 이어 갈지 본다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ModelInstallJobsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val scheduler = context.getSystemService(JobScheduler::class.java)

    private fun jobs(canUseNetwork: Boolean) = ModelInstallJobs(context, AppEdition("1", canUseNetwork), scheduler)

    @Test
    fun `맡긴 부탁은 앱이 다시 떠도 그대로 읽힌다`() {
        val download = InstallRequest.Download(ModelId.ASR_Q8, wifiOnly = false)
        val file = InstallRequest.LocalFile(ModelId.DIARIZATION, "content://files/1")
        jobs(canUseNetwork = true).run { start(download); start(file) }

        val reopened = jobs(canUseNetwork = true)
        assertThat(reopened.scheduled(ModelId.ASR_Q8)).isEqualTo(download)
        assertThat(reopened.scheduled(ModelId.DIARIZATION)).isEqualTo(file)
        assertThat(reopened.scheduled(ModelId.ASR_F16)).isNull()
    }

    @Test
    fun `Wi-Fi 로 받기는 요금이 붙지 않는 Wi-Fi 에서만, 모바일 데이터로 받기는 어느 연결에서나 돈다`() {
        val jobs = jobs(canUseNetwork = true)
        jobs.start(InstallRequest.Download(ModelId.ASR_Q8, wifiOnly = true))
        jobs.start(InstallRequest.Download(ModelId.DIARIZATION, wifiOnly = false))
        val (wifi, any) = scheduler.allPendingJobs.sortedBy(JobInfo::getId).map { checkNotNull(it.requiredNetwork) }

        val home = network(TRANSPORT_WIFI, isMetered = false)
        val hotspot = network(TRANSPORT_WIFI, isMetered = true)
        val mobile = network(TRANSPORT_CELLULAR, isMetered = true)
        val freeMobile = network(TRANSPORT_CELLULAR, isMetered = false)
        assertThat(listOf(home, hotspot, mobile, freeMobile).map(wifi::canBeSatisfiedBy)).containsExactly(true, false, false, false).inOrder()
        assertThat(listOf(home, hotspot, mobile, freeMobile).all(any::canBeSatisfiedBy)).isTrue()

        // 화면의 말도 같은 잣대로 가른다.
        assertThat(listOf(home, hotspot, mobile, freeMobile).map { it.reach() })
            .containsExactly(Reach.WIFI, Reach.METERED_WIFI, Reach.MOBILE, Reach.MOBILE).inOrder()
        assertThat(network(TRANSPORT_WIFI, isMetered = false, isValidated = false).reach()).isEqualTo(Reach.NONE)
    }

    @Test
    fun `여러 번 끊겨도 연결이 돌아오면 몇 분 안에 다시 받는다`() {
        jobs(canUseNetwork = true).start(InstallRequest.Download(ModelId.ASR_Q8, wifiOnly = false))
        val job = scheduler.allPendingJobs.single()
        // 두 배씩 늘리면 열 번째에는 네 시간을 넘긴다.
        assertThat(job.backoffPolicy).isEqualTo(JobInfo.BACKOFF_POLICY_LINEAR)
        assertThat(job.initialBackoffMillis * 10).isAtMost(2 * 60_000)
    }

    private fun network(transport: Int, isMetered: Boolean, isValidated: Boolean = true): NetworkCapabilities =
        ShadowNetworkCapabilities.newInstance().also {
            val shadow = shadowOf(it)
            shadow.addTransportType(transport)
            shadow.addCapability(NET_CAPABILITY_INTERNET)
            shadow.addCapability(NOT_VCN_MANAGED)
            if (isValidated) shadow.addCapability(NET_CAPABILITY_VALIDATED)
            if (!isMetered) shadow.addCapability(NET_CAPABILITY_NOT_METERED)
        }

    @Test
    fun `받는 도중에 offline 판으로 바꾸면 내려받기를 거두고, 파일 설치는 이어 간다`() {
        val file = InstallRequest.LocalFile(ModelId.DIARIZATION, "content://files/1")
        jobs(canUseNetwork = true).run { start(InstallRequest.Download(ModelId.ASR_Q8, wifiOnly = true)); start(file) }
        val extras = scheduler.allPendingJobs.map(JobInfo::getExtras)

        val offline = jobs(canUseNetwork = false)
        assertThat(extras.map(offline::requestIn)).containsExactly(null, file)
        assertThat(offline.scheduled(ModelId.ASR_Q8)).isNull()
        assertThat(offline.scheduled(ModelId.DIARIZATION)).isEqualTo(file)
        assertThat(offline.start(InstallRequest.Download(ModelId.ASR_F16, wifiOnly = true))).isFalse()
        assertThat(scheduler.allPendingJobs).hasSize(1)
    }

    private companion object {
        /** 공개되지 않은 상수. 통신사가 따로 묶어 다루지 않는 연결에는 늘 있고, `NetworkRequest` 가 스스로 요구한다. */
        const val NOT_VCN_MANAGED = 28
    }
}
