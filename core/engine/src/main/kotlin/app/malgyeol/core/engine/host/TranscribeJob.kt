package app.malgyeol.core.engine.host

import app.malgyeol.core.engine.ASR_CANCELLED
import app.malgyeol.core.engine.Phase
import app.malgyeol.core.engine.asrFailure
import app.malgyeol.core.engine.ipc.IEngineCallback
import app.malgyeol.core.engine.ipc.PieceMessage
import app.malgyeol.core.engine.ipc.StartedMessage
import app.malgyeol.core.engine.ipc.TranscribeCall
import app.malgyeol.core.engine.ipc.WordChangeMessage
import app.malgyeol.core.engine.jni.AsrNative
import app.malgyeol.core.engine.jni.NativeEngineException
import app.malgyeol.core.engine.jni.PieceSink
import app.malgyeol.core.engine.readBytes
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.Placement
import java.io.File

internal class TranscribeJob(private val call: TranscribeCall, private val scratch: File) : EngineJob {
    private val switch = CancelSwitch()
    private var phase = Phase.OPENING_MODEL

    override fun cancel() = switch.cancel()

    override fun run(callback: IEngineCallback): Outcome = try {
        val backend = if (call.useGpu) AsrNative.BACKEND_VULKAN else AsrNative.BACKEND_CPU
        val engine = AsrNative.open(call.modelPath, backend, threads)
        try {
            phase = Phase.RUNNING
            val words = call.words?.use { AsrNative.newWordList(it.readBytes()) } ?: NO_WORDS
            try {
                transcribe(engine, words, callback)
            } finally {
                if (words != NO_WORDS) AsrNative.freeWordList(words)
            }
        } finally {
            AsrNative.close(engine)
        }
    } catch (e: NativeEngineException) {
        if (e.code == ASR_CANCELLED) Outcome.Cancelled else Outcome.Failed(asrFailure(e.code, phase), "asr ${e.code}: ${e.message}")
    }

    private fun transcribe(engine: Long, words: Long, callback: IEngineCallback): Outcome {
        val (_, deviceName, precision, runtime) = AsrNative.describe(engine)
        val started = StartedMessage().also {
            it.precision = precision
            it.runtime = runtime
            it.settings = asrSettings(call.language, call.isCleanStyle, if (words != NO_WORDS) AsrNative.fingerprint(words) else null)
            it.deviceName = deviceName
        }
        if (!callback.onStarted(started)) return Outcome.Cancelled

        val token = AsrNative.newToken()
        switch.arm { AsrNative.cancel(token) }
        try {
            val sink = ChunkCollector { pieces, nextSample -> if (!callback.onPieces(pieces, nextSample)) switch.cancel() }
            val style = if (call.isCleanStyle) AsrNative.STYLE_CLEAN else AsrNative.STYLE_VERBATIM
            val (cpu, accelerator, share) = AsrNative.transcribe(
                engine, call.audioPath, call.language, style, call.startSample, scratch.path, words, token, sink,
            )
            return Outcome.Finished(Placement(deviceOf(cpu.toLong(), accelerator.toLong()), share))
        } finally {
            switch.disarm()
            AsrNative.freeToken(token)
        }
    }

    private companion object {
        const val NO_WORDS = 0L

        /**
         * S24 Ultra 의 8코어에서 여섯이 가장 빨랐고, 느린 코어 둘이 화면과 녹음 몫으로 남는다(docs/ACCURACY_REPORT.md).
         * 코어보다 많으면 스레드끼리 기다리느라 몇 배 느려진다.
         */
        val threads = minOf(6, Runtime.getRuntime().availableProcessors())
    }
}

/** 이어서 하기 전에 앞의 것과 견준다. 단어가 없으면 단어를 모르던 때와 같은 글이다. */
internal fun asrSettings(language: String, isCleanStyle: Boolean, wordsFingerprint: String?): String =
    "language=$language,style=${if (isCleanStyle) "clean" else "verbatim"}" + wordsFingerprint?.let { ",words=$it" }.orEmpty()

/** 구간을 모아 두었다가 묶음이 끝나면 한 번에 넘긴다. */
private class ChunkCollector(private val deliver: (Array<PieceMessage>, nextSample: Long) -> Unit) : PieceSink {
    private val pieces = mutableListOf<PieceMessage>()

    override fun onPiece(
        beginSample: Long,
        endSample: Long,
        text: String,
        words: Array<String>,
        times: LongArray,
        isFailed: Boolean,
    ) {
        pieces += PieceMessage().also {
            it.beginSample = beginSample
            it.endSample = endSample
            it.text = text
            it.words = words
            it.times = times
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

    override fun onChunkEnd(nextSample: Long) {
        deliver(pieces.toTypedArray(), nextSample)
        pieces.clear()
    }
}

/** 그래프 노드가 돈 장치마다의 수로 실제 장치를 정한다. */
internal fun deviceOf(cpuNodes: Long, acceleratorNodes: Long): ComputeDevice? = when {
    cpuNodes == 0L && acceleratorNodes == 0L -> null
    acceleratorNodes == 0L -> ComputeDevice.CPU
    cpuNodes == 0L -> ComputeDevice.GPU
    else -> ComputeDevice.MIXED
}
