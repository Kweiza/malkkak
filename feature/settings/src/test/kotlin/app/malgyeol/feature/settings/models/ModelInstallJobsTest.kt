package app.malgyeol.feature.settings.models

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import app.malgyeol.core.modelmanager.InstallRequest
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.feature.settings.AppEdition
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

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
}
