package app.malgyeol.core.processing

import app.malgyeol.core.database.model.PauseReason
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProcessingRulesTest {
    @Test
    fun `발열 단계 3 부터 쉬고 녹음이 가장 먼저다`() {
        assertThat((0..6).map { blockedBy(isRecording = false, thermalStatus = it) }).containsExactly(
            null, null, null, PauseReason.HEAT, PauseReason.HEAT, PauseReason.HEAT, PauseReason.HEAT,
        ).inOrder()
        assertThat(blockedBy(isRecording = true, thermalStatus = 4)).isEqualTo(PauseReason.RECORDING)
    }
}
