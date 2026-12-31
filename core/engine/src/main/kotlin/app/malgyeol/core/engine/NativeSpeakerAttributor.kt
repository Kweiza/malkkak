package app.malgyeol.core.engine

import app.malgyeol.core.engine.jni.AlignNative
import app.malgyeol.core.engine.jni.NativeEngineException
import app.malgyeol.core.inference.Attribution
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.RecognizedWord
import app.malgyeol.core.inference.SpeakerActivity
import app.malgyeol.core.inference.SpeakerAttributor
import app.malgyeol.core.inference.SpokenUtterance
import app.malgyeol.core.inference.WordSpeaker
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** 모델도 ggml 도 쓰지 않고 메모리가 단어 수에만 비례하므로 앱 본체에서 돌린다. */
internal class NativeSpeakerAttributor @Inject constructor() : SpeakerAttributor {
    override suspend fun attribute(words: List<RecognizedWord>, activity: Flow<SpeakerActivity>): Attribution =
        withContext(Dispatchers.Default) {
            var session = 0L
            try {
                activity.collect { part ->
                    if (session == 0L) session = open(words, part.speakerCount, part.frameMicros)
                    AlignNative.pushFrames(session, part.firstFrame, part.probabilities, part.frameCount)
                }
                if (session == 0L) session = open(words, DEFAULT_SPEAKERS, DEFAULT_FRAME_MICROS)
                read(AlignNative.finish(session), words.size)
            } catch (e: NativeEngineException) {
                throw EngineException(EngineFailure.ATTRIBUTION_FAILED, "align ${e.code}: ${e.message}", e)
            } finally {
                if (session != 0L) AlignNative.close(session)
            }
        }

    private fun open(words: List<RecognizedWord>, speakers: Int, frameMicros: Int): Long = AlignNative.open(
        speakers, frameMicros,
        texts = Array(words.size) { words[it].text },
        times = LongArray(words.size * 2) { i -> words[i / 2].run { if (i % 2 == 0) startMillis else endMillis } },
    )

    private fun read(result: Long, wordCount: Int): Attribution = try {
        val confidences = FloatArray(wordCount)
        Attribution(
            words = AlignNative.words(result, confidences).rows(AlignNative.WORD_FIELDS) { i, at ->
                WordSpeaker(at(0).toSlot(), confidences[i], at(1) != 0L, at(2) != 0L, at(3).toSlot())
            },
            utterances = AlignNative.utterances(result).rows(AlignNative.UTTERANCE_FIELDS) { _, at ->
                SpokenUtterance(
                    slot = at(0).toSlot(), firstWord = at(1).toInt(), wordCount = at(2).toInt(),
                    uncertainWords = at(3).toInt(), overlappedWords = at(4).toInt(), startMillis = at(5), endMillis = at(6),
                )
            },
        )
    } finally {
        AlignNative.freeResult(result)
    }

    private fun <T> LongArray.rows(width: Int, build: (index: Int, at: (Int) -> Long) -> T): List<T> =
        List(size / width) { row -> build(row) { this[row * width + it] } }

    /** 근거가 없는 단어의 화자는 음수로 온다. */
    private fun Long.toSlot(): Int? = takeIf { it >= 0 }?.toInt()

    private companion object {
        /** 확률이 하나도 없을 때(아주 짧은 녹음)만 쓴다. 모든 단어가 「모름」이 된다. */
        const val DEFAULT_SPEAKERS = 8
        const val DEFAULT_FRAME_MICROS = 10_000
    }
}
