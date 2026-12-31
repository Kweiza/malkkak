package app.malgyeol

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** 새 버전을 묻고 알리는 코드는 online 판에만 들어간다. 판마다 따로 돈다. */
class UpdateRulesTest {
    @Test
    fun `offline 판에는 새 버전을 묻는 코드가 없다`() {
        val hasUpdates = runCatching { Class.forName("app.malgyeol.feature.update.UpdateViewModel") }.isSuccess
        assertThat(hasUpdates).isEqualTo(BuildConfig.CAN_USE_NETWORK)
    }
}
