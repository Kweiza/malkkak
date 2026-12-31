package app.malgyeol.core.processing

import app.malgyeol.core.inference.Attribution
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.DiarizationEngine
import app.malgyeol.core.inference.DiarizationRequest
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.EngineReport
import app.malgyeol.core.inference.ListedWord
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.RecognizedWord
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.SpeakerActivity
import app.malgyeol.core.inference.SpeakerAttributor
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.SpokenUtterance
import app.malgyeol.core.inference.TranscriptPiece
import app.malgyeol.core.inference.TranscriptionEngine
import app.malgyeol.core.inference.TranscriptionRequest
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.WordSpeaker
import app.malgyeol.core.processing.measure.DeviceProbe
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow

// 가짜 엔진. 1초를 한 조각으로 내고, 시킨 자리에서 멈추거나 실패한다. 진짜처럼 뒤가 더 올 소리에서는 확정된 것만 낸다.

internal val NPU_MODEL = VerifiedModel(File("w8"), "npu", "r1", "w8", "ccc")

internal abstract class FakeEngine(private val name: String, private val log: MutableList<String>) {
    var hangAfter = Int.MAX_VALUE
    var hung = CompletableDeferred<Unit>()
    var failOnceWith: EngineException? = null
    var onChunk: (Int) -> Unit = {}
    var onClose: () -> Unit = {}
    var made = 0
    var settings = "설정"

    /** 앞의 이만큼은 다 푼 뒤에 몰아서 넘긴다. 빠진 말을 다시 듣는 엔진이 그런다. */
    var held = 0

    /** 켜면 결과에 그 1초의 소리가 묻어난다. 소리를 잘못 만들어 주면 결과가 달라진다. */
    var isListening = false

    /** 엔진 프로세스가 떠 있다. */
    @Volatile var isOpen = false
        private set

    fun reset() {
        hangAfter = Int.MAX_VALUE
        hung = CompletableDeferred()
    }

    protected fun heard(audio: SpeechAudio, second: Int): Int = if (!isListening) 0 else RandomAccessFile(audio.file, "r").use {
        val bytes = ByteArray(16_000 * 4)
        it.seek(44 + second * bytes.size.toLong())
        it.readFully(bytes)
        bytes.contentHashCode()
    }

    protected fun <T> events(
        from: Long,
        audio: SpeechAudio,
        settings: String = this.settings,
        onOpen: () -> Unit = {},
        chunk: (second: Int) -> EngineEvent.Chunk<T>,
    ): Flow<EngineEvent<T>> = flow {
        log += "$name 열기 $from"
        check(!isOpen) { "$name 엔진이 둘이다" }
        isOpen = true
        try {
            onOpen()
            emit(EngineEvent.Started(EngineReport("q8_0", "가짜", settings, "CPU")))
            val waiting = mutableListOf<EngineEvent.Chunk<T>>()
            for (second in (from / 16_000).toInt() until (audio.totalSamples / 16_000).toInt()) {
                if (second == hangAfter) {
                    hung.complete(Unit)
                    awaitCancellation()
                }
                made++
                onChunk(second)
                if (audio.settles((second + 1) * 16_000L)) waiting += chunk(second)
                if (second + 1 >= held) waiting.also { it.forEach { chunk -> emit(chunk) } }.clear()
                emit(EngineEvent.Step((second + 1) * 16_000L))
                failOnceWith?.let { failOnceWith = null; throw it }
            }
        } finally {
            log += "$name 닫기"
            isOpen = false
            onClose()
        }
        emit(EngineEvent.Finished)
    }
}

/** 빠진 말을 다시 들으라고 하면 세 단어마다 하나는 되찾은 것이라고 한다. */
internal class FakeTranscriber(log: MutableList<String>) : FakeEngine("전사", log), TranscriptionEngine {
    val devices = mutableListOf<ComputeDevice>()
    val words = mutableListOf<List<ListedWord>>()
    var rules = 1

    /** NPU 는 이 조각을 만들지 못하고 실패한다. 0 이면 열지 못한다. */
    var npuFailsAt: Int? = null

    override fun transcribe(request: TranscriptionRequest): Flow<EngineEvent<List<TranscriptPiece>>> {
        devices += request.device
        words += request.words
        val settings = settings + (if (request.rehearsMissed) ",rehear" else "") +
            if (request.words.isEmpty()) "" else ",words=$rules/${request.words}"
        val isOnNpu = request.device == ComputeDevice.NPU
        fun failAt(second: Int) {
            if (isOnNpu && npuFailsAt?.let { second >= it } == true) throw EngineException(EngineFailure.NPU_FAILED, "시험")
        }
        val placement = Placement(request.device, if (isOnNpu) null else if (request.device == ComputeDevice.GPU) 1.0 else 0.0)
        return events(request.startSample, request.audio, settings, onOpen = { if (npuFailsAt == 0) failAt(0) }) { second ->
            failAt(second)
            val end = (second + 1) * 16_000L
            val sound = if (isListening) ":${heard(request.audio, second)}" else ""
            val word = RecognizedWord("w$second$sound", second * 1_000L, second * 1_000L + 500, isRecovered = request.rehearsMissed && second % 3 == 1)
            EngineEvent.Chunk(listOf(TranscriptPiece(end - 16_000, end, word.text, listOf(word))), ResumePoint(end), placement)
        }
    }
}

internal class FakeDiarizer(private val log: MutableList<String>) : FakeEngine("분리", log), DiarizationEngine {
    var rejectsState = false

    override fun diarize(request: DiarizationRequest): Flow<EngineEvent<SpeakerActivity>> {
        val from = request.resumeFrom
        // 상태에는 어디까지 했는지가 들어 있다. 엉뚱한 상태를 받으면 진짜 엔진처럼 거절한다.
        val isMatching = from.nextSample == 0L || from.engineState?.decodeToString()?.toLong() == from.nextSample / 16_000
        if (from.nextSample > 0 && (rejectsState || !isMatching)) return flow {
            log += "분리 열기 ${from.nextSample}"
            throw EngineException(EngineFailure.STATE_REJECTED, "시험")
        }
        return events(from.nextSample, request.audio) { second ->
            val sound = heard(request.audio, second).toFloat()
            EngineEvent.Chunk(
                SpeakerActivity(second * 100L, 10_000, 8, FloatArray(800) { second + it / 800f + sound }),
                ResumePoint((second + 1) * 16_000L, "${second + 1}".encodeToByteArray()),
                Placement(ComputeDevice.CPU, 0.0),
            )
        }
    }
}

/** 부를 때마다 시계가 10ms 간다. */
internal class FakeProbe(private val hasEngine: () -> Boolean) : DeviceProbe {
    private var now = 0L
    override fun clockMillis(): Long = synchronized(this) { now.also { now += 10 } }
    override fun thermalStatus() = 1
    override fun appMemoryBytes(): Long? = null
    override fun engineMemoryBytes(): Long? = 5_000L.takeIf { hasEngine() }
}

internal object FakeAttributor : SpeakerAttributor {
    override suspend fun attribute(words: List<RecognizedWord>, activity: Flow<SpeakerActivity>) = Attribution(
        words.indices.map { WordSpeaker(activity.slot(it), 0.9f, isUncertain = false, isOverlapped = false, otherSlot = null) },
        words.mapIndexed { i, word -> SpokenUtterance(activity.slot(i), i, 1, 0, 0, word.startMillis, word.endMillis) },
    )

    /** 근거가 없으면 누구라고 하지 않는다. */
    private suspend fun Flow<SpeakerActivity>.slot(word: Int): Int? = if (firstOrNull() == null) null else word % 2
}
