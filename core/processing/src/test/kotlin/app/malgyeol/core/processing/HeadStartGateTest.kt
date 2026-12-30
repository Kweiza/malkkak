package app.malgyeol.core.processing

import android.app.ActivityManager
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HeadStartGateTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = RuntimeEnvironment.getApplication()
    private val settings by lazy { ProcessingSettings(folder.settingsFile("s")) }
    private val installed = MutableStateFlow(setOf(ModelRole.TRANSCRIPTION, ModelRole.NPU_ENCODER))
    private val isHot = MutableStateFlow(false)
    private val power = MutableStateFlow(Power(isPlugged = false, percent = 80))
    private val asked = AtomicInteger()

    private val models = object : VerifiedModels {
        override fun observe(role: ModelRole): Flow<VerifiedModel?> =
            MutableStateFlow(VerifiedModel(File("m"), role.name, "r1", "q8_0", "aaa").takeIf { role in installed.value })
        override suspend fun find(role: ModelRole) = observe(role).first()
        override fun reportUnusable(role: ModelRole, model: VerifiedModel) = Unit
    }

    /** 새로 만들면 지금 설치된 모델을 본다. */
    private fun gate() = DeviceHeadStartGate(
        context, settings, Transcriber(FakeTranscriber(mutableListOf()), models, settings), models,
        isHot.onStart { asked.incrementAndGet() }, power.onStart { asked.incrementAndGet() },
    )

    private suspend fun isOpen() = gate().isOpen.first()

    @Test
    fun `처음 값은 꺼짐이고, 하지 않을 때는 열과 배터리를 묻지도 않는다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        assertThat(isOpen()).isFalse()
        settings.setStartsWhileRecording(true)
        installed.value = setOf(ModelRole.TRANSCRIPTION)
        assertThat(isOpen()).isFalse()
        installed.value = setOf(ModelRole.TRANSCRIPTION, ModelRole.NPU_ENCODER)
        settings.setTranscriptionDevice(ComputeDevice.CPU)
        assertThat(isOpen()).isFalse()
        settings.setTranscriptionDevice(ComputeDevice.NPU)
        settings.setAutoTranscription(AutoTranscription.OFF)
        assertThat(isOpen()).isFalse()
        assertThat(asked.get()).isEqualTo(0)

        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        assertThat(isOpen()).isTrue()
    }

    @Test
    fun `뜨겁거나 배터리나 메모리가 모자라면 열지 않는다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        settings.setStartsWhileRecording(true)
        isHot.value = true
        assertThat(isOpen()).isFalse()
        isHot.value = false
        power.value = Power(isPlugged = false, percent = 20)
        assertThat(isOpen()).isFalse()
        power.value = Power(isPlugged = true, percent = 20)
        assertThat(isOpen()).isTrue()

        val memory = shadowOf(context.getSystemService(ActivityManager::class.java))
        suspend fun opens(available: Long, isLow: Boolean = false): Boolean {
            memory.setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = available; lowMemory = isLow })
            return withTimeoutOrNull(500) { gate().awaitOpen() } != null
        }
        assertThat(opens(2_200_000_000)).isTrue()
        assertThat(opens(2_199_999_999)).isFalse()
        assertThat(opens(4_000_000_000, isLow = true)).isFalse()
    }
}
