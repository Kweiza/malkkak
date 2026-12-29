package app.malgyeol.core.database.model

// 이름이 그대로 DB 에 들어간다. 바꾸면 마이그레이션이 필요하다.

enum class RecordingState { RECORDING, SAVED }

enum class MarkerKind { BOOKMARK, MEMO }

enum class GapKind { USER_PAUSE, SILENCED_BY_SYSTEM, DEVICE_LOST, OVERRUN }

/** 하는 순서대로 적는다. */
enum class RunStage { TRANSCRIBE, DIARIZE }

enum class RunState { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELLED }

/** 하던 일을 잠깐 멈춘 까닭. 까닭이 사라지면 저장한 자리부터 잇는다. */
enum class PauseReason {
    /** 기기가 뜨겁다. */
    HEAT,

    /** 녹음하는 동안에는 녹음이 먼저다. */
    RECORDING,

    /** 시스템이 하루에 허락하는 백그라운드 처리 시간을 다 썼다. 앱을 열면 다시 채워진다. */
    TIME_LIMIT,

    /** 앱이 여러 번 끝나 버려 저절로 다시 시작하지 않는다. 사용자가 이어서 하기를 눌러야 한다. */
    INTERRUPTED,
}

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
