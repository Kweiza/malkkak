package app.malgyeol.core.database.model

// 이름이 그대로 DB 에 들어간다. 바꾸면 마이그레이션이 필요하다.

enum class RecordingState {
    RECORDING, SAVED,

    /** 완전히 지우기로 했다. 파일과 행을 다 지울 때까지만 있고 어디에도 보이지 않는다. */
    DELETED,
}

enum class MarkerKind { BOOKMARK, MEMO }

enum class GapKind {
    USER_PAUSE,
    SILENCED_BY_SYSTEM,
    DEVICE_LOST,
    OVERRUN,

    /** 가져온 파일이 잘렸거나 깨져 있어 여기까지만 있다. 얼마나 모자란지 모르면 길이가 0 이다. */
    SOURCE_CUT,
}

/** 하는 순서대로 적는다. */
enum class RunStage { TRANSCRIBE, DIARIZE }

enum class RunState {
    QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELLED,

    /** 화자 나누기에만 있다. 모델이 없어 하지 않고 넘어갔다. 전사는 화자 없이 끝났고, 나중에 화자만 나눌 수 있다. */
    SKIPPED,
}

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

    /** 녹음하면서 앞부분을 미리 하는 중이다. 녹음이 끝나면 그때 고른 것과 배터리를 보고 이을지 정한다. 그 전에는 줄에 서지 않는다. */
    HEAD_START,

    /** 저절로 전사하기로 했는데 전사 모델이 아직 없다. 모델이 준비되면 그때 고른 것과 배터리를 보고 다시 정한다. */
    MODEL,

    /** 충전기를 꽂을 때까지 미뤘다. 꽂으면 저절로 하고, 사용자가 먼저 이어서 하기를 눌러도 된다. */
    CHARGER,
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

/** 무엇을 고쳤나. */
enum class EditKind {
    /** 사람이 발화 하나의 글을 고쳤다. */
    TEXT,

    /** 자주 쓰는 단어를 이미 전사한 글에서 찾아 바꿨다. */
    DICTIONARY,

    /** 받아 적을 때 자주 쓰는 단어로 바꿔 적은 곳을 원래 들린 말로 되돌렸다. */
    WORD_REVERT,

    /** 발화의 화자를 바꿨다. */
    SPEAKER,

    /** 발화 하나를 둘로 나눴다. */
    SPLIT,
    RENAME,
    MERGE,
    UNMERGE,
}
