package app.malgyeol.feature.settings.models

import android.content.res.Resources
import androidx.annotation.StringRes
import app.malgyeol.core.modelmanager.InstallActivity.Waiting
import app.malgyeol.core.modelmanager.InstallActivity.Waiting.Why
import app.malgyeol.core.modelmanager.InstallRequest
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.feature.settings.R
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ModelTextsTest {
    private val resources: Resources = RuntimeEnvironment.getApplication().resources

    private fun assertWaiting(why: Why, wifiOnly: Boolean, reach: Reach?, @StringRes text: Int, isHeldUp: Boolean) {
        val now = status(Waiting(0, 10, why), ModelId.ASR_Q8, InstallRequest.Download(ModelId.ASR_Q8, wifiOnly))
        assertThat(resources.activityText(checkNotNull(now.activity), now.request, reach)).isEqualTo(resources.getString(text))
        assertThat(now.isHeldUp(reach)).isEqualTo(isHeldUp)
    }

    @Test
    fun `무엇을 기다리는지 사실대로 말한다`() {
        assertWaiting(Why.START, wifiOnly = true, Reach.MOBILE, R.string.models_waiting_wifi, isHeldUp = true)
        assertWaiting(Why.START, wifiOnly = true, Reach.NONE, R.string.models_waiting_wifi, isHeldUp = true)
        // Wi-Fi 에 붙어 있는 사람에게 Wi-Fi 를 기다린다고만 하면 까닭을 알 수 없다.
        assertWaiting(Why.START, wifiOnly = true, Reach.METERED_WIFI, R.string.models_waiting_free_wifi, isHeldUp = true)
        assertWaiting(Why.START, wifiOnly = false, Reach.NONE, R.string.models_waiting_internet, isHeldUp = true)
        assertWaiting(Why.START, wifiOnly = true, Reach.WIFI, R.string.models_waiting, isHeldUp = false)
        assertWaiting(Why.START, wifiOnly = false, Reach.MOBILE, R.string.models_waiting, isHeldUp = false)
        // 연결은 있는데 받다가 끊겼다. 곧 시작한다고 하지 않는다.
        assertWaiting(Why.RETRY, wifiOnly = false, Reach.MOBILE, R.string.models_waiting_retry, isHeldUp = true)
        assertWaiting(Why.RETRY, wifiOnly = true, Reach.MOBILE, R.string.models_waiting_wifi, isHeldUp = true)
        assertWaiting(Why.TURN, wifiOnly = true, Reach.MOBILE, R.string.models_waiting_next, isHeldUp = false)
        // 알림은 지금 연결을 모른다.
        assertWaiting(Why.START, wifiOnly = true, reach = null, R.string.models_waiting, isHeldUp = false)
    }
}
