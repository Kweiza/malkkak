package app.malgyeol.core.modelmanager.install

import com.google.common.truth.Truth.assertThat
import java.io.IOException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceSpaceTest {
    @get:Rule val folder = TemporaryFolder()

    private fun space(allocatable: () -> Long) = DeviceSpace(RuntimeEnvironment.getApplication(), folder.root.resolve("models")) { allocatable() }

    @Test
    fun `시스템이 내줄 수 있다고 답한 만큼이다`() = assertThat(space { 1_234 }.available()).isEqualTo(1_234)

    /** 저장장치에 문제가 있으면 시스템이 답하지 못한다. 모델을 받자는 안내와 받는 작업, 모델 관리가 모두 이것을 묻는다. */
    @Test
    fun `시스템이 답하지 못하면 튕기지 않고 파일 시스템이 아는 만큼으로 센다`() {
        val space = space { throw IOException("Failed to find a storage device") }
        assertThat(space.available()).isGreaterThan(0)
    }
}
