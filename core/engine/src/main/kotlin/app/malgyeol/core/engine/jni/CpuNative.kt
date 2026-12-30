package app.malgyeol.core.engine.jni

/** `native/asr/include/malgyeol_asr.h` 의 `mg_asr_cpu_supported`. 앱 본체에서 올리는 가벼운 라이브러리에 [WordNative] 와 함께 있다. */
internal object CpuNative {
    init {
        System.loadLibrary("malgyeol_words")
    }

    external fun isSupported(): Boolean
}
