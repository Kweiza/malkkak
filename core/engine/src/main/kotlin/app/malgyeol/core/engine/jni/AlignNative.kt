package app.malgyeol.core.engine.jni

/** `native/align/include/malgyeol_align.h`. 실패하면 [NativeEngineException] 을 던진다. */
internal object AlignNative {
    init {
        System.loadLibrary("malgyeol_attribution")
    }

    const val WORD_FIELDS = 4
    const val UTTERANCE_FIELDS = 7

    /** @param times 단어마다 시작, 끝(ms) */
    external fun open(speakers: Int, frameMicros: Int, texts: Array<String>, times: LongArray): Long
    external fun close(session: Long)
    external fun pushFrames(session: Long, firstFrame: Long, probabilities: FloatArray, frames: Int)
    external fun finish(session: Long): Long
    external fun freeResult(result: Long)

    /** 단어마다 화자, 불확실, 겹침, 함께 말한 화자. 확신 정도는 [confidences] 에 적힌다. */
    external fun words(result: Long, confidences: FloatArray): LongArray

    /** 묶음마다 화자, 첫 단어, 단어 수, 불확실한 단어 수, 겹친 단어 수, 시작, 끝(ms). */
    external fun utterances(result: Long): LongArray
}
