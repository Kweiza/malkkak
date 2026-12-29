package app.malgyeol.core.processing

/** 녹음이 끝났을 때 저절로 전사할지. 이름이 그대로 저장된다. */
enum class AutoTranscription { OFF, CHARGING, ALWAYS }

/** 방금 끝난 녹음을 어떻게 할지. */
internal enum class AutoPlan { NOTHING, NOW, WHEN_CHARGING }

/** 배터리가 이만큼 이하면 저절로 시작하지 않고 충전기를 기다린다. */
internal const val AUTO_MIN_PERCENT = 20

/** 배터리가 이만큼 이하면 하던 전사도 멈추고 충전기를 기다린다. */
internal const val STOP_PERCENT = 10

internal fun planFor(choice: AutoTranscription, hasModels: Boolean, power: Power): AutoPlan = when {
    choice == AutoTranscription.OFF || !hasModels -> AutoPlan.NOTHING
    choice == AutoTranscription.CHARGING || power.isBelow(AUTO_MIN_PERCENT) -> AutoPlan.WHEN_CHARGING
    else -> AutoPlan.NOW
}
