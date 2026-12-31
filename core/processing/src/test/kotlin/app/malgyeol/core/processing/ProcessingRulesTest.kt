package app.malgyeol.core.processing

import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.inference.ModelRole
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProcessingRulesTest {
    @Test
    fun `뜨거우면 쉬고 녹음이 가장 먼저다`() {
        val power = Power(isPlugged = false, percent = 50)
        assertThat(blockedBy(isRecording = false, isHot = false, power)).isNull()
        assertThat(blockedBy(isRecording = false, isHot = true, power)).isEqualTo(PauseReason.HEAT)
        assertThat(blockedBy(isRecording = true, isHot = true, power)).isEqualTo(PauseReason.RECORDING)
    }

    @Test
    fun `배터리가 10 퍼센트 이하이고 충전하지 않을 때만 충전기를 기다린다`() {
        fun reason(isPlugged: Boolean, percent: Int?) = blockedBy(isRecording = false, isHot = false, Power(isPlugged, percent))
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
        fun plan(choice: AutoTranscription, power: Power, hasModel: Boolean = true) = planFor(choice, hasModel, power)
        for (power in listOf(full, low, charging)) {
            assertThat(plan(AutoTranscription.OFF, power)).isEqualTo(AutoPlan.NOTHING)
            assertThat(plan(AutoTranscription.OFF, power, hasModel = false)).isEqualTo(AutoPlan.NOTHING)
            // 배터리는 모델이 준비된 뒤에 본다.
            assertThat(plan(AutoTranscription.ALWAYS, power, hasModel = false)).isEqualTo(AutoPlan.WHEN_MODEL_IS_READY)
            assertThat(plan(AutoTranscription.CHARGING, power, hasModel = false)).isEqualTo(AutoPlan.WHEN_MODEL_IS_READY)
            // 꽂혀 있어도 작업에 맡긴다. 그래야 충전기를 빼면 멈춘다.
            assertThat(plan(AutoTranscription.CHARGING, power)).isEqualTo(AutoPlan.WHEN_CHARGING)
        }
        assertThat(plan(AutoTranscription.ALWAYS, full)).isEqualTo(AutoPlan.NOW)
        assertThat(plan(AutoTranscription.ALWAYS, low)).isEqualTo(AutoPlan.WHEN_CHARGING)
        assertThat(plan(AutoTranscription.ALWAYS, charging)).isEqualTo(AutoPlan.NOW)
    }

    @Test
    fun `녹음하면서 미리 하는 것은 끝나자마자 저절로 할 녹음뿐이다`() {
        val full = Power(isPlugged = false, percent = 80)
        val low = Power(isPlugged = false, percent = 20)
        val charging = Power(isPlugged = true, percent = 5)
        fun may(choice: AutoTranscription) = listOf(full, low, charging).map { maySpendWhileRecording(choice, it) }
        assertThat(may(AutoTranscription.OFF)).containsExactly(false, false, false).inOrder()
        assertThat(may(AutoTranscription.ALWAYS)).containsExactly(true, false, true).inOrder()
        assertThat(may(AutoTranscription.CHARGING)).containsExactly(false, false, true).inOrder()
    }
}
