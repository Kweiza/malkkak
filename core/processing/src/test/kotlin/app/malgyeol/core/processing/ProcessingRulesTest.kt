package app.malgyeol.core.processing

import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.inference.ModelRole
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProcessingRulesTest {
    @Test
    fun `발열 단계 3 부터 쉬고 녹음이 가장 먼저다`() {
        val power = Power(isPlugged = false, percent = 50)
        assertThat((0..6).map { blockedBy(isRecording = false, thermalStatus = it, power) }).containsExactly(
            null, null, null, PauseReason.HEAT, PauseReason.HEAT, PauseReason.HEAT, PauseReason.HEAT,
        ).inOrder()
        assertThat(blockedBy(isRecording = true, thermalStatus = 4, power)).isEqualTo(PauseReason.RECORDING)
    }

    @Test
    fun `배터리가 10 퍼센트 이하이고 충전하지 않을 때만 충전기를 기다린다`() {
        fun reason(isPlugged: Boolean, percent: Int?) = blockedBy(false, thermalStatus = 0, Power(isPlugged, percent))
        assertThat(reason(isPlugged = false, percent = 11)).isNull()
        assertThat(reason(isPlugged = false, percent = 10)).isEqualTo(PauseReason.CHARGER)
        assertThat(reason(isPlugged = true, percent = 3)).isNull()
        assertThat(reason(isPlugged = false, percent = null)).isNull()
    }

    @Test
    fun `화자를 나누지 않으면 화자 모델이 없어도 된다`() {
        assertThat(TranscriptDefaults().neededModels).containsExactly(ModelRole.TRANSCRIPTION, ModelRole.DIARIZATION).inOrder()
        assertThat(TranscriptDefaults(hasSpeakers = false).neededModels).containsExactly(ModelRole.TRANSCRIPTION)
    }

    @Test
    fun `저절로 전사할지는 고른 것과 배터리로 정한다`() {
        val full = Power(isPlugged = false, percent = 80)
        val low = Power(isPlugged = false, percent = 20)
        val charging = Power(isPlugged = true, percent = 5)
        fun plan(choice: AutoTranscription, power: Power, hasModels: Boolean = true) = planFor(choice, hasModels, power)
        for (power in listOf(full, low, charging)) {
            assertThat(plan(AutoTranscription.OFF, power)).isEqualTo(AutoPlan.NOTHING)
            assertThat(plan(AutoTranscription.ALWAYS, power, hasModels = false)).isEqualTo(AutoPlan.NOTHING)
            // 꽂혀 있어도 작업에 맡긴다. 그래야 충전기를 빼면 멈춘다.
            assertThat(plan(AutoTranscription.CHARGING, power)).isEqualTo(AutoPlan.WHEN_CHARGING)
        }
        assertThat(plan(AutoTranscription.ALWAYS, full)).isEqualTo(AutoPlan.NOW)
        assertThat(plan(AutoTranscription.ALWAYS, low)).isEqualTo(AutoPlan.WHEN_CHARGING)
        assertThat(plan(AutoTranscription.ALWAYS, charging)).isEqualTo(AutoPlan.NOW)
    }
}
