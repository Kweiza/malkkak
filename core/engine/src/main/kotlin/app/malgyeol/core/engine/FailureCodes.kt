package app.malgyeol.core.engine

import app.malgyeol.core.inference.EngineFailure

/** 상태 코드가 난 때. 「파일이 없다」가 모델인지 소리인지는 이것으로만 가른다. */
internal enum class Phase { OPENING_MODEL, RUNNING }

/** 취소. 실패가 아니다. */
internal const val ASR_CANCELLED = 1
internal const val DIAR_CANCELLED = 3

/** NPU 에 맡긴 encoder 가 실패했다. 여는 때에도 이것으로 알린다. */
internal const val ASR_ENCODER_FAILED = 20

/** `mg_asr_status` 를 앱의 말로 바꾼다. */
internal fun asrFailure(code: Int, phase: Phase): EngineFailure = when (code) {
    11 -> if (phase == Phase.OPENING_MODEL) EngineFailure.MODEL_MISSING else EngineFailure.AUDIO_UNREADABLE
    12 -> if (phase == Phase.OPENING_MODEL) EngineFailure.MODEL_UNUSABLE else EngineFailure.AUDIO_UNREADABLE
    13 -> EngineFailure.MODEL_UNUSABLE
    14 -> EngineFailure.DEVICE_UNAVAILABLE
    15 -> EngineFailure.AUDIO_UNREADABLE
    16 -> EngineFailure.OUT_OF_MEMORY
    17 -> EngineFailure.INFERENCE_FAILED
    19 -> EngineFailure.PRECISION_UNSAFE
    ASR_ENCODER_FAILED -> EngineFailure.NPU_FAILED
    else -> EngineFailure.INTERNAL // 잘못된 인자(10), 겹쳐 부름(18). 앱의 잘못이다
}

/** `mg_diar_status` 를 앱의 말로 바꾼다. */
internal fun diarFailure(code: Int): EngineFailure = when (code) {
    2 -> EngineFailure.MODEL_UNUSABLE
    5 -> EngineFailure.STATE_REJECTED
    7 -> EngineFailure.OUT_OF_MEMORY
    8 -> EngineFailure.INFERENCE_FAILED
    else -> EngineFailure.INTERNAL
}
