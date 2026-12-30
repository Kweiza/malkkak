package app.malgyeol.core.engine

import android.content.Context
import android.os.RemoteException
import app.malgyeol.core.engine.ipc.ActivityMessage
import app.malgyeol.core.engine.ipc.DiarizeCall
import app.malgyeol.core.engine.ipc.IEngine
import app.malgyeol.core.engine.ipc.IEngineCallback
import app.malgyeol.core.engine.ipc.PieceMessage
import app.malgyeol.core.engine.ipc.PlacementMessage
import app.malgyeol.core.engine.ipc.StartedMessage
import app.malgyeol.core.engine.ipc.TranscribeCall
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.DiarizationEngine
import app.malgyeol.core.inference.DiarizationRequest
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.EngineReport
import app.malgyeol.core.inference.NpuCheck
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.RecognizedWord
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.SpeakerActivity
import app.malgyeol.core.inference.TranscriptPiece
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.TranscriptionEngine
import app.malgyeol.core.inference.TranscriptionRequest
import app.malgyeol.core.inference.WordChange
import app.malgyeol.core.inference.toLines
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class RemoteTranscriptionEngine @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val npuChecks: NpuCheckBook,
) : TranscriptionEngine {
    override fun transcribe(request: TranscriptionRequest): Flow<EngineEvent<List<TranscriptPiece>>> {
        val encoder = request.npuEncoder ?: return open(request, onNpuChecked = null)
        return npuChecks.checked(encoder) { open(request, it) }
    }

    /** @param onNpuChecked 있으면 전사하기 전에 NPU 를 확인하고 부른다. */
    private fun open(
        request: TranscriptionRequest,
        onNpuChecked: ((NpuCheck) -> Unit)?,
    ): Flow<EngineEvent<List<TranscriptPiece>>> = remote(context, patienceFor(request.device)) { engine, handoff ->
        val words = request.words.takeIf { it.isNotEmpty() }?.toLines()?.encodeToByteArray()?.toSharedMemory("asr-words")
        val call = TranscribeCall().also {
            it.modelPath = request.model.file.path
            it.useGpu = request.device == ComputeDevice.GPU
            it.npuEncoderPath = request.npuEncoder?.file?.path
            it.checksNpu = onNpuChecked != null
            it.audioPath = request.audio.file.path
            it.language = request.language ?: "auto"
            it.isCleanStyle = request.style == TranscriptStyle.CLEAN
            it.rehearsMissed = request.rehearsMissed
            it.startSample = request.startSample
            it.isGrowing = request.audio.isGrowing
            it.words = words
        }
        words.use {
            engine.transcribe(call, object : EngineCallback<List<TranscriptPiece>>(handoff) {
                override fun onNpuChecked(isRight: Boolean, detail: String) = checkNotNull(onNpuChecked)(NpuCheck(isRight, detail))

                // 뒤가 더 오면 달라질 조각은 버린다. 다음에 그 자리부터 다시 푼다.
                override fun onPieces(pieces: Array<PieceMessage>, nextSample: Long, placement: PlacementMessage) =
                    !request.audio.settles(nextSample) ||
                        handoff.deliver(EngineEvent.Chunk(pieces.map(PieceMessage::toPiece), ResumePoint(nextSample), placement.toPlacement()))

                override fun onStep(decoded: Int, count: Int) =
                    handoff.deliver(EngineEvent.Step(sampleAt(decoded, count, request.startSample, request.audio.totalSamples)))
            })
        }
    }
}

internal class RemoteDiarizationEngine @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : DiarizationEngine {
    override fun diarize(request: DiarizationRequest): Flow<EngineEvent<SpeakerActivity>> = remote(context) { engine, handoff ->
        val state = request.resumeFrom.engineState?.toSharedMemory("diar-resume")
        val call = DiarizeCall().also {
            it.modelPath = request.model.file.path
            it.audioPath = request.audio.file.path
            it.totalSamples = request.audio.totalSamples
            it.startSample = request.resumeFrom.nextSample
            it.isGrowing = request.audio.isGrowing
            it.state = state
        }
        state.use {
            engine.diarize(call, object : EngineCallback<SpeakerActivity>(handoff) {
                // 조각마다 결과가 나오므로 푼 자리와 넘긴 자리가 늘 같다.
                override fun onActivity(message: ActivityMessage) =
                    handoff.deliver(message.toChunk()) && handoff.deliver(EngineEvent.Step(message.nextSample))
            })
        }
    }
}

/**
 * 엔진 프로세스를 띄워 일을 하나 시킨다. 모으는 쪽이 도중에 떠나면 프로세스를 끝내 계산을 곧바로 멈춘다.
 *
 * 끝까지 간 프로세스도 다시 쓰지 않는다. 다음 일이 모델을 올리기 전에 앞의 것이 쥔 것이 모두 돌아와야 하고, NPU 실행기는
 * 프로세스에 하나만 만들 수 있다(native/npu/include/malgyeol_npu.h). 모델은 어차피 일마다 새로 연다.
 */
private fun <T> remote(
    context: Context,
    patience: Duration = Duration.INFINITE,
    start: (IEngine, Handoff<T>) -> Unit,
): Flow<EngineEvent<T>> = flow {
    val handoff = Handoff<T>(patience)
    val connection = EngineConnection(context, onDied = { handoff.stop(it) })
    try {
        val engine = withTimeoutOrNull(patience) { connection.open() } ?: throw noAnswer(patience)
        try {
            start(engine, handoff)
        } catch (e: RemoteException) {
            throw EngineException(EngineFailure.ENGINE_DIED, "시작하지 못했다", e)
        }
        emitAll(handoff.events)
    } finally {
        handoff.abandon()
        withContext(NonCancellable) { connection.kill() }
    }
}

/**
 * NPU 를 부른 것이 돌아오지 않으면 기다리는 사이 뒤의 녹음까지 멈춘다. CPU 로 이을 수 있으므로 끊는다.
 *
 * 첫 조각을 내기 전에 소리를 끝까지 푸는데 한 시간짜리에 1분 남짓이 든다. 그보다 훨씬 길게 둔다.
 */
internal fun patienceFor(device: ComputeDevice): Duration = if (device == ComputeDevice.NPU) 10.minutes else Duration.INFINITE

/** 엔진은 푼 조각의 수만 알린다. 조각의 길이가 고르다고 보고 [start] 와 [total] 사이의 자리로 옮긴다. */
internal fun sampleAt(decoded: Int, count: Int, start: Long, total: Long): Long =
    if (count > 0) start + (total - start) * decoded / count else start

private abstract class EngineCallback<T>(private val handoff: Handoff<T>) : IEngineCallback.Stub() {
    override fun onNpuChecked(isRight: Boolean, detail: String): Unit = error("전사가 아니다")

    override fun onStarted(message: StartedMessage): Boolean = handoff.deliver(
        EngineEvent.Started(EngineReport(message.precision, message.runtime, message.settings, message.deviceName, message.npuCheckMillis)),
    )

    override fun onPieces(pieces: Array<PieceMessage>, nextSample: Long, placement: PlacementMessage): Boolean = error("전사가 아니다")

    override fun onStep(decoded: Int, count: Int): Boolean = error("전사가 아니다")

    override fun onActivity(message: ActivityMessage): Boolean = error("화자 분리가 아니다")

    override fun onFinished() = handoff.finish()

    override fun onCancelled() = handoff.stop(null)

    override fun onFailed(failure: String, detail: String) =
        handoff.stop(EngineException(EngineFailure.valueOf(failure), detail))
}

private fun PlacementMessage.toPlacement() =
    Placement(device?.let(ComputeDevice::valueOf), acceleratorShare.takeUnless(Double::isNaN))

private fun PieceMessage.toPiece() = TranscriptPiece(
    beginSample = beginSample,
    endSample = endSample,
    text = text,
    words = words.mapIndexed { i, word -> RecognizedWord(word, times[2 * i], times[2 * i + 1], recovered[i]) },
    isFailed = isFailed,
    changes = changes.map {
        WordChange(it.word, it.original, it.start, it.end, it.firstWord.takeIf { first -> first >= 0 }, it.wordCount, it.scoreGap)
    },
)

private fun ActivityMessage.toChunk() = EngineEvent.Chunk(
    output = SpeakerActivity(firstFrame, frameMicros, speakerCount, probabilities),
    // 이 콜백이 돌아가면 엔진이 같은 메모리에 다음 상태를 쓴다. 그 전에 베낀다.
    resume = ResumePoint(nextSample, state.use { memory -> memory.readBytes(stateBytes) }),
    placement = placement.toPlacement(),
)
