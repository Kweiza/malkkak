package app.malgyeol.core.engine.jni

/** 받아 적은 구간을 차례로 받는다. 전사를 부른 스레드에서 불리고, 돌아가야 다음으로 간다. */
internal interface PieceSink {
    /**
     * @param times 단어마다 시작, 끝(ms)
     * @param recovered 단어마다, 빠진 말을 다시 들어 되찾은 것인가
     */
    fun onPiece(
        beginSample: Long,
        endSample: Long,
        text: String,
        words: Array<String>,
        times: LongArray,
        recovered: BooleanArray,
        isFailed: Boolean,
    )

    /** 바로 앞 구간에서 등록한 단어로 바꿔 적은 자리. 시각을 맞추지 못했으면 [firstWord] 가 음수다. */
    fun onWordChange(word: String, original: String, start: Int, end: Int, firstWord: Int, wordCount: Int, scoreGap: Float)

    /**
     * 앞의 구간들까지가 한 묶음이다. 이어서 할 수 있는 자리는 여기뿐이다.
     *
     * @param cpuNodes 이 묶음에서 CPU 가 돌린 그래프 연산의 수. [acceleratorNodes] 는 가속기가 돌린 수다.
     * @param acceleratorShare 행렬곱 연산량 가운데 가속기의 몫, 0~1.
     */
    fun onChunkEnd(nextSample: Long, cpuNodes: Long, acceleratorNodes: Long, acceleratorShare: Double)

    /**
     * 조각 하나를 풀었다. 그때까지 끝난 묶음은 모두 왔다. 돌아올 때까지 다음 조각을 시작하지 않는다.
     *
     * @param decoded 이번에 푼 조각의 수. [count] 는 이번에 풀 조각의 수다.
     */
    fun onStep(decoded: Int, count: Int)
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

    /** encoder 는 [NpuNative] 가 돌리고 나머지는 CPU 가 한다. 모델 파일에서 decoder 만 올린다. */
    external fun openWithEncoder(modelPath: String, encoder: Long, threads: Int): Long
    external fun close(engine: Long)

    /** backend, 장치 이름, 정밀도, 런타임 */
    external fun describe(engine: Long): Array<String>

    external fun newToken(): Long
    external fun cancel(token: Long)
    external fun freeToken(token: Long)

    /** @param lines 한 줄에 단어 하나, 탭 뒤로 발음. 표준 UTF-8. 쓸 수 없는 것이 하나라도 있으면 던진다. */
    external fun newWordList(lines: ByteArray): Long

    /** 단어와 발음, 고르는 규칙이 같으면 같다. */
    external fun fingerprint(words: Long): String
    external fun freeWordList(words: Long)

    external fun transcribe(
        engine: Long,
        wavPath: String,
        language: String,
        style: Int,
        rehearsMissed: Boolean,
        startSample: Long,
        words: Long,
        token: Long,
        sink: PieceSink,
    )
}
