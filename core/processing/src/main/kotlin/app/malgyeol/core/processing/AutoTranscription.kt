package app.malgyeol.core.processing

import app.malgyeol.core.database.model.PauseReason

/** 녹음이 끝났을 때 저절로 전사할지. 이름이 그대로 저장된다. */
enum class AutoTranscription { OFF, CHARGING, ALWAYS }

/**
 * 끝난 녹음을 어떻게 할지.
 *
 * @property waitsFor 저절로 하되 이것이 풀릴 때까지 줄에 세우지 않는다.
 */
internal enum class AutoPlan(val waitsFor: PauseReason? = null) {
    NOTHING,
    NOW,
    WHEN_MODEL_IS_READY(PauseReason.MODEL),
    WHEN_CHARGING(PauseReason.CHARGER),
}

/** 배터리가 이만큼 이하면 저절로 시작하지 않고 충전기를 기다린다. */
internal const val AUTO_MIN_PERCENT = 20

/** 배터리가 이만큼 이하면 하던 전사도 멈추고 충전기를 기다린다. */
internal const val STOP_PERCENT = 10

internal fun planFor(choice: AutoTranscription, hasModel: Boolean, power: Power): AutoPlan = when {
    choice == AutoTranscription.OFF -> AutoPlan.NOTHING
    // 모델부터다. 준비되면 다시 정하므로 충전기는 그때 본다.
    !hasModel -> AutoPlan.WHEN_MODEL_IS_READY
    choice == AutoTranscription.CHARGING || power.isBelow(AUTO_MIN_PERCENT) -> AutoPlan.WHEN_CHARGING
    else -> AutoPlan.NOW
}

/** 끝나면 곧바로 할 녹음이라 지금 미리 해도 되는가. 끝난 뒤에 충전기를 기다릴 것은 녹음하는 동안에도 하지 않는다. */
internal fun maySpendWhileRecording(choice: AutoTranscription, power: Power): Boolean = when (choice) {
    AutoTranscription.OFF -> false
    AutoTranscription.CHARGING -> power.isPlugged
    AutoTranscription.ALWAYS -> !power.isBelow(AUTO_MIN_PERCENT)
}
