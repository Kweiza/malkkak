package app.malgyeol.core.engine.jni

/** 받아 적은 구간을 차례로 받는다. 전사를 부른 스레드에서 불리고, 돌아가야 다음으로 간다. */
internal interface PieceSink {
    /** @param times 단어마다 시작, 끝(ms) */
    fun onPiece(beginSample: Long, endSample: Long, text: String, words: Array<String>, times: LongArray, isFailed: Boolean)

    /** 앞의 구간들까지가 한 묶음이다. 이어서 할 수 있는 자리는 여기뿐이다. */
    fun onChunkEnd(nextSample: Long)
}

/** `native/asr/include/malgyeol_asr.h`. 실패하면 [NativeEngineException] 을 던진다. */
internal object AsrNative {
    init {
        System.loadLibrary("malgyeol_engine")
    }

    const val BACKEND_CPU = 1
    const val BACKEND_VULKAN = 2
    const val STYLE_VERBATIM = 0
    const val STYLE_CLEAN = 1

    external fun isAvailable(backend: Int): Boolean
    external fun open(modelPath: String, backend: Int, threads: Int): Long
    external fun close(engine: Long)

    /** backend, 장치 이름, 정밀도, 런타임 */
    external fun describe(engine: Long): Array<String>

    external fun newToken(): Long
    external fun cancel(token: Long)
    external fun freeToken(token: Long)

    /** CPU 에서 돈 노드 수, 가속기에서 돈 노드 수, 행렬곱 가운데 가속기의 몫 */
    external fun transcribe(
        engine: Long,
        wavPath: String,
        language: String,
        style: Int,
        startSample: Long,
        scratchDir: String,
        token: Long,
        sink: PieceSink,
    ): DoubleArray
}
