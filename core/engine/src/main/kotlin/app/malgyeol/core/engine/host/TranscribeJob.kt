package app.malgyeol.core.engine.host

import app.malgyeol.core.engine.ASR_CANCELLED
import app.malgyeol.core.engine.ASR_ENCODER_FAILED
import app.malgyeol.core.engine.Phase
import app.malgyeol.core.engine.asrFailure
import app.malgyeol.core.engine.ipc.IEngineCallback
import app.malgyeol.core.engine.ipc.PieceMessage
import app.malgyeol.core.engine.ipc.StartedMessage
import app.malgyeol.core.engine.ipc.TranscribeCall
import app.malgyeol.core.engine.ipc.WordChangeMessage
import app.malgyeol.core.engine.jni.AsrNative
import app.malgyeol.core.engine.jni.NativeEngineException
import app.malgyeol.core.engine.jni.NpuNative
import app.malgyeol.core.engine.jni.PieceSink
import app.malgyeol.core.engine.readBytes
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.Placement
import java.io.File
import kotlin.time.Duration
import kotlin.time.measureTimedValue

/** @param libraries 앱의 네이티브 라이브러리가 풀려 있는 폴더. */
internal class TranscribeJob(private val call: TranscribeCall, private val libraries: File) : EngineJob {
    private var phase = Phase.OPENING_MODEL
    private val npuEncoder: String? = call.npuEncoderPath
    private var checkTook = Duration.ZERO
    override val yieldsToRecording get() = call.isGrowing

    override fun run(callback: IEngineCallback): Outcome = try {
        withEngine(callback) { engine ->
            phase = Phase.RUNNING
            val words = call.words?.use { AsrNative.newWordList(it.readBytes()) } ?: NO_WORDS
            try {
                transcribe(engine, words, callback)
            } finally {
                if (words != NO_WORDS) AsrNative.freeWordList(words)
            }
        }
    } catch (e: NativeEngineException) {
        if (e.code == ASR_CANCELLED) Outcome.Cancelled else Outcome.Failed(asrFailure(e.code, phase), "asr ${e.code}: ${e.message}")
    }

    private fun withEngine(callback: IEngineCallback, use: (engine: Long) -> Outcome): Outcome {
        val npu = npuEncoder?.let(::openNpu) ?: NO_NPU
        try {
            if (npu != NO_NPU && call.checksNpu) checkNpu(npu, callback)
            val engine = when {
                npu != NO_NPU -> AsrNative.openWithEncoder(call.modelPath, NpuNative.encoder(npu), threads)
                call.useGpu -> AsrNative.open(call.modelPath, AsrNative.BACKEND_VULKAN, threads)
                else -> AsrNative.open(call.modelPath, AsrNative.BACKEND_CPU, threads)
            }
            try {
                return use(engine)
            } finally {
                AsrNative.close(engine)
            }
        } finally {
            if (npu != NO_NPU) NpuNative.close(npu)
        }
    }

    private fun openNpu(model: String): Long = try {
        NpuNative.open(libraries.path, model)
    } catch (e: LinkageError) {
        throw NativeEngineException(ASR_ENCODER_FAILED, "라이브러리를 올리지 못했다: ${e.message}")
    }

    /** 틀린 답을 내는 NPU 로는 전사를 시작하지 않는다. */
    private fun checkNpu(npu: Long, callback: IEngineCallback) {
        val reference = checkNotNull(javaClass.getResourceAsStream(NPU_CHECK)) { "앱에 $NPU_CHECK 이 없다" }.use { it.readBytes() }
        val (answer, took) = measureTimedValue { NpuNative.check(npu, reference) }
        checkTook = took
        val (verdict, compared) = answer
        val isRight = verdict == NpuNative.RIGHT
        val detail = "$compared, ${took.inWholeMilliseconds} ms"
        callback.onNpuChecked(isRight, detail)
        if (!isRight) throw NativeEngineException(ASR_ENCODER_FAILED, "NPU 가 틀린 답을 냈다: $detail")
    }

    private fun transcribe(engine: Long, words: Long, callback: IEngineCallback): Outcome {
        val (_, deviceName, precision, runtime) = AsrNative.describe(engine)
        val started = StartedMessage().also {
            it.precision = precision
            it.runtime = runtime
            it.settings = asrSettings(
                call.language, call.isCleanStyle, call.rehearsMissed, if (words != NO_WORDS) AsrNative.fingerprint(words) else null,
            )
            it.deviceName = if (npuEncoder != null) "$NPU_NAME + $deviceName" else deviceName
            it.npuCheckMillis = checkTook.inWholeMilliseconds
        }
        if (!callback.onStarted(started)) return Outcome.Cancelled

        val token = AsrNative.newToken()
        try {
            val sink = ChunkCollector(callback, isOnNpu = npuEncoder != null, cancel = { AsrNative.cancel(token) })
            val style = if (call.isCleanStyle) AsrNative.STYLE_CLEAN else AsrNative.STYLE_VERBATIM
            AsrNative.transcribe(engine, call.audioPath, call.language, style, call.rehearsMissed, call.startSample, words, token, sink)
            return Outcome.Finished
        } finally {
            AsrNative.freeToken(token)
        }
    }

    private companion object {
        const val NO_WORDS = 0L
        const val NO_NPU = 0L

        /** 소리를 흉내 낸 짧은 입력과 공식 encoder 의 답. `reference/npu/make_check.py` 가 만든다. */
        const val NPU_CHECK = "/npu/check.bin"

        /** 실행기가 스스로 밝히지 않아 여기 적는다. QNN 은 Hexagon NPU 를 이렇게 부른다. */
        const val NPU_NAME = "QNN HTP"

        /**
         * S24 Ultra 의 8코어에서 여섯이 가장 빨랐고, 느린 코어 둘이 화면과 녹음 몫으로 남는다(docs/ACCURACY_REPORT.md).
         * 코어보다 많으면 스레드끼리 기다리느라 몇 배 느려진다.
         */
        val threads = minOf(6, Runtime.getRuntime().availableProcessors())
    }
}

/** 이어서 하기 전에 앞의 것과 견준다. 단어가 없거나 다시 듣지 않으면 그것을 모르던 때와 같은 글이다. */
internal fun asrSettings(language: String, isCleanStyle: Boolean, rehearsMissed: Boolean, wordsFingerprint: String?): String =
    listOfNotNull(
        "language=$language",
        "style=${if (isCleanStyle) "clean" else "verbatim"}",
        "rehear=missed".takeIf { rehearsMissed },
        wordsFingerprint?.let { "words=$it" },
    ).joinToString(",")

/** 구간을 모아 두었다가 묶음이 끝나면 한 번에 넘긴다. 받는 쪽이 그만 받겠다고 하면 [cancel] 한다. */
private class ChunkCollector(
    private val callback: IEngineCallback,
    private val isOnNpu: Boolean,
    private val cancel: () -> Unit,
) : PieceSink {
    private val pieces = mutableListOf<PieceMessage>()

    override fun onPiece(
        beginSample: Long,
        endSample: Long,
        text: String,
        words: Array<String>,
        times: LongArray,
        recovered: BooleanArray,
        isFailed: Boolean,
    ) {
        pieces += PieceMessage().also {
            it.beginSample = beginSample
            it.endSample = endSample
            it.text = text
            it.words = words
            it.times = times
            it.recovered = recovered
            it.isFailed = isFailed
            it.changes = emptyArray()
        }
    }

    override fun onWordChange(word: String, original: String, start: Int, end: Int, firstWord: Int, wordCount: Int, scoreGap: Float) {
        pieces.last().changes += WordChangeMessage().also {
            it.word = word
            it.original = original
            it.start = start
            it.end = end
            it.firstWord = firstWord
            it.wordCount = wordCount
            it.scoreGap = scoreGap
        }
    }

    override fun onChunkEnd(nextSample: Long, cpuNodes: Long, acceleratorNodes: Long, acceleratorShare: Double) {
        val placement = placementOf(isOnNpu, cpuNodes, acceleratorNodes, acceleratorShare)
        if (!callback.onPieces(pieces.toTypedArray(), nextSample, placement.toMessage())) cancel()
        pieces.clear()
    }

    override fun onStep(decoded: Int, count: Int) {
        if (!callback.onStep(decoded, count)) cancel()
    }
}

/**
 * 조각 하나를 계산한 자리.
 *
 * 노드의 수에는 엔진이 스스로 돌린 것만 있어, encoder 를 NPU 에 맡기면 decoder 의 것만 남는다. NPU 실행기는 연산 하나라도
 * CPU 로 넘어가는 모델은 열지 않으므로(native/npu/src/npu.cpp), 조각이 나왔으면 그 encoder 는 NPU 에서 돈 것이다.
 */
internal fun placementOf(isOnNpu: Boolean, cpuNodes: Long, acceleratorNodes: Long, acceleratorShare: Double): Placement {
    val device = deviceOf(cpuNodes, acceleratorNodes)?.let { if (isOnNpu) ComputeDevice.NPU else it }
    return Placement(device, acceleratorShare.takeUnless { device == null || device == ComputeDevice.NPU })
}

/** 그래프 노드가 돈 장치마다의 수로 실제 장치를 정한다. */
internal fun deviceOf(cpuNodes: Long, acceleratorNodes: Long): ComputeDevice? = when {
    cpuNodes == 0L && acceleratorNodes == 0L -> null
    acceleratorNodes == 0L -> ComputeDevice.CPU
    cpuNodes == 0L -> ComputeDevice.GPU
    else -> ComputeDevice.MIXED
}
