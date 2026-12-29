package app.malgyeol.core.engine

import android.content.Context
import android.os.RemoteException
import app.malgyeol.core.engine.ipc.ActivityMessage
import app.malgyeol.core.engine.ipc.DiarizeCall
import app.malgyeol.core.engine.ipc.IEngine
import app.malgyeol.core.engine.ipc.IEngineCallback
import app.malgyeol.core.engine.ipc.PieceMessage
import app.malgyeol.core.engine.ipc.StartedMessage
import app.malgyeol.core.engine.ipc.TranscribeCall
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.DiarizationEngine
import app.malgyeol.core.inference.DiarizationRequest
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.EngineReport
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
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class RemoteTranscriptionEngine @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : TranscriptionEngine {
    override fun transcribe(request: TranscriptionRequest): Flow<EngineEvent<List<TranscriptPiece>>> = remote(context) { engine, handoff ->
        val words = request.words.takeIf { it.isNotEmpty() }?.toLines()?.encodeToByteArray()?.toSharedMemory("asr-words")
        val call = TranscribeCall().also {
            it.modelPath = request.model.file.path
            it.useGpu = request.device == ComputeDevice.GPU
            it.audioPath = request.audio.file.path
            it.language = request.language ?: "auto"
            it.isCleanStyle = request.style == TranscriptStyle.CLEAN
            it.startSample = request.startSample
            it.words = words
        }
        words.use {
            engine.transcribe(call, object : EngineCallback<List<TranscriptPiece>>(handoff) {
                override fun onPieces(pieces: Array<PieceMessage>, nextSample: Long) =
                    handoff.deliver(EngineEvent.Chunk(pieces.map(PieceMessage::toPiece), ResumePoint(nextSample)))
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
            it.state = state
        }
        state.use {
            engine.diarize(call, object : EngineCallback<SpeakerActivity>(handoff) {
                override fun onActivity(message: ActivityMessage) = handoff.deliver(message.toChunk())
            })
        }
    }
}

/** 엔진 프로세스에 묶고, 일을 하나 시키고, 멈춘 것을 확인한 뒤 푼다. */
private fun <T> remote(context: Context, start: (IEngine, Handoff<T>) -> Unit): Flow<EngineEvent<T>> = flow {
    val handoff = Handoff<T>()
    val connection = EngineConnection(context, onDied = { handoff.stop(it) })
    try {
        val engine = connection.open()
        try {
            start(engine, handoff)
        } catch (e: RemoteException) {
            throw EngineException(EngineFailure.ENGINE_DIED, "시작하지 못했다", e)
        }
        emitAll(handoff.events)
    } finally {
        handoff.abandon()
        withContext(NonCancellable) {
            if (!handoff.hasStopped.isCompleted && connection.cancel()) {
                // 다음 단계가 다른 모델을 올리기 전에 이 모델이 내려가야 한다.
                withTimeoutOrNull(STOP_TIMEOUT) { handoff.hasStopped.await() }
            }
            connection.close()
        }
    }
}

private val STOP_TIMEOUT = 30.seconds

private abstract class EngineCallback<T>(private val handoff: Handoff<T>) : IEngineCallback.Stub() {
    override fun onStarted(message: StartedMessage): Boolean = handoff.deliver(
        EngineEvent.Started(EngineReport(message.precision, message.runtime, message.settings, message.deviceName)),
    )

    override fun onPieces(pieces: Array<PieceMessage>, nextSample: Long): Boolean = error("전사가 아니다")

    override fun onActivity(message: ActivityMessage): Boolean = error("화자 분리가 아니다")

    override fun onFinished(device: String?, acceleratorShare: Double) =
        handoff.finish(EngineEvent.Finished(Placement(device?.let(ComputeDevice::valueOf), acceleratorShare)))

    override fun onCancelled() = handoff.stop(null)

    override fun onFailed(failure: String, detail: String) =
        handoff.stop(EngineException(EngineFailure.valueOf(failure), detail))
}

private fun PieceMessage.toPiece() = TranscriptPiece(
    beginSample = beginSample,
    endSample = endSample,
    text = text,
    words = words.mapIndexed { i, word -> RecognizedWord(word, times[2 * i], times[2 * i + 1]) },
    isFailed = isFailed,
    changes = changes.map {
        WordChange(it.word, it.original, it.start, it.end, it.firstWord.takeIf { first -> first >= 0 }, it.wordCount, it.scoreGap)
    },
)

private fun ActivityMessage.toChunk() = EngineEvent.Chunk(
    output = SpeakerActivity(firstFrame, frameMicros, speakerCount, probabilities),
    // 이 콜백이 돌아가면 엔진이 같은 메모리에 다음 상태를 쓴다. 그 전에 베낀다.
    resume = ResumePoint(nextSample, state.use { memory -> memory.readBytes(stateBytes) }),
)
