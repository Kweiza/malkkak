package app.malgyeol.core.inference

import kotlinx.coroutines.flow.Flow

/** 단어 하나의 화자. 근거가 없으면 [slot] 이 null 이다. */
data class WordSpeaker(
    val slot: Int?,
    /** 0~1. 앞뒤 단어까지 본 이 화자의 확률. */
    val confidence: Float,
    /** 근거가 약하다. [slot] 은 가장 그럴듯한 쪽일 뿐이니 확정된 화자처럼 보여 주지 않는다. */
    val isUncertain: Boolean,
    /** 이 단어 동안 둘 이상이 함께 말한다. */
    val isOverlapped: Boolean,
    /** 겹쳤을 때 함께 말한 사람. 단어를 베껴 이 사람에게 붙이지 않는다. */
    val otherSlot: Int?,
)

/** 한 사람이 이어 말한 단어 묶음. [firstWord] 부터 [wordCount] 개다. */
data class SpokenUtterance(
    val slot: Int?,
    val firstWord: Int,
    val wordCount: Int,
    val uncertainWords: Int,
    val overlappedWords: Int,
    val startMillis: Long,
    val endMillis: Long,
)

/** 넣은 단어와 같은 순서, 같은 개수다. 모든 단어가 정확히 한 묶음에 들어간다. */
data class Attribution(val words: List<WordSpeaker>, val utterances: List<SpokenUtterance>)

/** 단어 시각과 화자 확률을 합쳐 단어마다 화자를 정한다. 실패하면 [EngineException] 을 던진다. */
interface SpeakerAttributor {
    /** [activity] 는 녹음 처음부터 빈틈없이 이어진 조각이다. 한 번에 한 조각만 들고 있는다. */
    suspend fun attribute(words: List<RecognizedWord>, activity: Flow<SpeakerActivity>): Attribution
}
