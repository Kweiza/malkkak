package app.malgyeol.feature.settings.models

import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.modelmanager.ModelSettings
import app.malgyeol.core.processing.ProcessingSettings
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SavedOptionalModelWishTest {
    @Test
    fun `답을 남기고, CPU 로 전사하기로 골랐으면 받지 않기로 한 것으로 본다`() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        val processing = ProcessingSettings(context, DirectEdits, { true })
        val wish = SavedOptionalModelWish(ModelSettings(context, DirectEdits), processing)
        assertThat(wish.observe().first()).isEqualTo(OptionalWish.UNASKED)
        wish.save(false)
        assertThat(wish.observe().first()).isEqualTo(OptionalWish.DECLINED)
        wish.save(true)
        assertThat(wish.observe().first()).isEqualTo(OptionalWish.WANTED)
        processing.setTranscriptionDevice(ComputeDevice.CPU)
        assertThat(wish.observe().first()).isEqualTo(OptionalWish.DECLINED)
        processing.setTranscriptionDevice(ComputeDevice.NPU)
        assertThat(wish.observe().first()).isEqualTo(OptionalWish.WANTED)
    }
}
