package app.malgyeol.core.engine.jni

/** `native/asr/include/malgyeol_asr.h` 의 `mg_asr_list_word_valid`. 모델도 ggml 도 싣지 않는다. */
internal object WordNative {
    init {
        System.loadLibrary("malgyeol_words")
    }

    external fun isUsable(text: String): Boolean
}
