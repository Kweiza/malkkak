package app.malgyeol.core.inference

/** 처리가 실패한 까닭. 이름이 그대로 DB 에 남으므로 바꾸면 마이그레이션이 필요하다. */
enum class EngineFailure {
    MODEL_MISSING,

    /** 모델 파일이 깨졌거나 이 엔진의 모델이 아니다. */
    MODEL_UNUSABLE,

    /** 이 빌드나 기기에서 그 장치를 못 쓴다. 다른 장치로 몰래 바꾸지 않는다. */
    DEVICE_UNAVAILABLE,

    /** 이 장치에서 틀린 답이 나온다고 알려진 정밀도다. */
    PRECISION_UNSAFE,

    /** 원본 녹음을 읽지 못했다. */
    AUDIO_UNREADABLE,

    /** 16kHz 로 바꾼 소리를 둘 공간이 모자란다. */
    STORAGE_FULL,

    OUT_OF_MEMORY,

    /** 저장해 둔 엔진 상태가 지금 모델이나 설정과 맞지 않는다. 처음부터 다시 해야 한다. */
    STATE_REJECTED,

    INFERENCE_FAILED,

    /** NPU 로 열지 못했거나 도중에 NPU 가 실패했다. CPU 로 이으므로 녹음의 실패로 남지 않는다. */
    NPU_FAILED,

    /** 엔진 프로세스가 죽었다. 메모리 부족이 확인되면 [OUT_OF_MEMORY] 로 적는다. */
    ENGINE_DIED,

    /** 단어에 화자를 붙이지 못했다. */
    ATTRIBUTION_FAILED,

    INTERNAL,
}

/** @property detail 엔진이 준 코드와 설명. 전사한 글은 넣지 않는다. */
class EngineException(
    val failure: EngineFailure,
    val detail: String,
    cause: Throwable? = null,
) : Exception("$failure: $detail", cause)
