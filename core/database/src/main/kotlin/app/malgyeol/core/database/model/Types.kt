package app.malgyeol.core.database.model

// 이름이 그대로 DB 에 들어간다. 바꾸면 마이그레이션이 필요하다.

enum class RecordingState { RECORDING, SAVED }

enum class MarkerKind { BOOKMARK, MEMO }

enum class GapKind { USER_PAUSE, SILENCED_BY_SYSTEM, DEVICE_LOST, OVERRUN }

enum class RunStage { TRANSCRIBE, DIARIZE }

enum class RunState { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELLED }

/** 단어 시각을 누가 정했나. */
enum class WordTimeSource {
    /** 전사 모델이 직접 냈다. */
    MODEL,

    /** 정렬기가 소리와 글을 맞춰 냈다. */
    ALIGNER,

    /** 앞뒤 시각 사이를 나눈 값이다. 정확하다고 보여 주지 않는다. */
    INTERPOLATED,
}

enum class EditSource { USER, DICTIONARY }
