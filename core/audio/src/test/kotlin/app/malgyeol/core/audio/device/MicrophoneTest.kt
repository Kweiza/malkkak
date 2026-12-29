package app.malgyeol.core.audio.device

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MicrophoneTest {
    private val builtIn = Microphone(1, MicrophoneKind.BUILT_IN, null)
    private val buds = Microphone(7, MicrophoneKind.BLUETOOTH, "Buds")
    private val headset = Microphone(8, MicrophoneKind.BLUETOOTH, "Headset")

    @Test
    fun `다시 연결해 번호가 바뀌어도 이름으로 찾는다`() {
        val choice = headset.choice
        val reconnected = headset.copy(deviceId = 42)
        assertThat(listOf(builtIn, buds, reconnected).resolve(choice)).isEqualTo(reconnected)
    }

    @Test
    fun `고른 마이크가 사라지면 내장 마이크로 돌아간다`() {
        assertThat(listOf(builtIn).resolve(buds.choice)).isEqualTo(builtIn)
        assertThat(emptyList<Microphone>().resolve(buds.choice)).isNull()
    }
}
