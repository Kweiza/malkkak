package app.malgyeol.core.processing

import android.util.Log
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.DictionaryRepository
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.VerifiedModels
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 녹음하는 동안 이미 정해진 앞부분을 미리 처리한다. 녹음이 끝나면 [RecordingProcessor] 가 남은 뒷부분만 한다.
 *
 * 결과는 끝난 뒤에 한꺼번에 한 것과 같다. 확정되지 않은 것은 엔진이 내지 않고([SpeechAudio.isGrowing]), 저장하고 잇는 길은 처리하다
 * 끊겼을 때와 같다. 녹음이 끝나거나 되살릴 때까지는 줄에 서지 않아([PauseReason.HEAD_START]) 여기서만 만진다. 그때 이을지는
 * [Processing] 이 정한다.
 *
 * 녹음이 먼저다. 무엇이든 실패하면 이 녹음에서는 더 하지 않는다. 사용자에게 알리지도 않는다. 끝난 뒤에 같은 일이 생기면 그때 알린다.
 */
@Singleton
class HeadStart internal constructor(
    private val repository: ProcessingRepository,
    private val dictionary: DictionaryRepository,
    private val models: VerifiedModels,
    private val settings: ProcessingSettings,
    private val transcriber: Transcriber,
    private val stages: StageRunner,
    private val maker: SpeechAudioMaker,
    private val files: RecordingFiles,
    private val leftBehind: LeftBehind,
    private val gate: HeadStartGate,
    private val turn: EngineTurn,
    private val io: CoroutineDispatcher,
    private val wait: suspend (Duration) -> Unit,
) {
    @Inject
    constructor(
        repository: ProcessingRepository,
        dictionary: DictionaryRepository,
        models: VerifiedModels,
        settings: ProcessingSettings,
        transcriber: Transcriber,
        stages: StageRunner,
        maker: SpeechAudioMaker,
        files: RecordingFiles,
        leftBehind: LeftBehind,
        gate: HeadStartGate,
        turn: EngineTurn,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(repository, dictionary, models, settings, transcriber, stages, maker, files, leftBehind, gate, turn, io, { delay(it) })

    /** 녹음하는 동안 부른다. 녹음이 끝나면 취소한다. 하던 조각은 버려지고 저장한 데까지 남는다. */
    suspend fun follow(recordingId: String): Unit = withContext(io) {
        try {
            while (true) {
                gate.isOpen.first { it } // 할 수 없는 동안에는 녹음 파일도 열지 않는다.
                awaitSound(recordingId, transcribed(recordingId) + SAMPLES_AT_ONCE)
                gate.awaitOpen()
                // 쉬어야 하면 하던 것을 버린다. 모델을 쥔 채 기다리면 녹음하는 동안 메모리를 차지한다.
                runUntil({ gate.isOpen.first { !it } }) { turn.mutex.withLock { advance(recordingId) } }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "미리 하기를 그만둔다: ${e.withoutMessage()}")
        }
    }

    /** 미리 해 둔 것이 있고, [options] 와 지금 단어장과 지금 장치로 처음부터 하는 것과 같은 것인가. */
    suspend fun hasStarted(recordingId: String, options: TranscriptOptions): Boolean {
        val transcription = repository.run(recordingId, RunStage.TRANSCRIBE) ?: return false
        val started = TranscriptOptions(
            transcription.language, checkNotNull(transcription.style), repository.hasDiarization(recordingId), transcription.usesWords,
        )
        if (started != options) return false
        if (transcription.processedSamples == 0L) return true
        // encoder 의 정밀도가 달라 글이 조금 다를 수 있다. 앞뒤를 다른 장치로 하면 한꺼번에 한 것과 같지 않다.
        if (transcription.npuModel?.sha256 != transcriber.encoder()?.sha256) return false
        if (!options.usesWords) return true
        return repository.savedWords(transcription.id) == dictionary.listedFor(recordingId)
    }

    private suspend fun awaitSound(recordingId: String, samples: Long) {
        while (true) {
            val missing = samples - maker.settledSamples(files.audio(recordingId))
            if (missing <= 0) return
            // 잠깐 멈춘 녹음은 시간이 가도 늘지 않는다.
            wait(SpeechAudio.samplesToMillis(missing).milliseconds.coerceAtLeast(ASK_AGAIN))
        }
    }

    private suspend fun transcribed(recordingId: String): Long = repository.run(recordingId, RunStage.TRANSCRIBE)?.processedSamples ?: 0

    /** 두 단계를 차례로, 저장한 자리부터 한 번에 할 만큼 잇는다. */
    private suspend fun advance(recordingId: String) {
        leftBehind.settle()
        val options = settings.defaults.first().toOptions()
        // 고른 것이나 단어장이 그새 바뀌었으면 처음부터 다시 한다. 끝난 뒤에 하면 새것으로 할 것이다.
        if (!hasStarted(recordingId, options)) repository.startWhileRecording(recordingId, options, System.currentTimeMillis())
        val before = transcribed(recordingId)
        val until = before + SAMPLES_AT_ONCE
        val speech = files.speech(recordingId)
        try {
            for (stage in RunStage.entries) {
                val run = repository.run(recordingId, stage) ?: continue
                val model = models.find(stage.role) ?: continue
                check(run.processedSamples == 0L || run.continuesWith(model)) { "그새 모델이 바뀌었다" }
                val from = if (run.processedSamples == 0L) ResumePoint(0) else repository.resumePoint(run)
                val audio = maker.makeSoFar(
                    files.audio(recordingId), speech, from.nextSample, until, currentCoroutineContext()::ensureActive,
                )
                stages.run(run, model, audio, from)
            }
        } finally {
            maker.discard(speech)
        }
        check(transcribed(recordingId) > before) { "나아가지 않았다" }
    }

    private companion object {
        const val TAG = "HeadStart"

        /**
         * 한 번에 이만큼씩 한다. NPU 는 조각 8개를 한 묶음으로 돌리고 조각은 30초보다 짧지 않으므로, 이만큼이면 늘 한 묶음에 든다.
         * 마지막 조각은 확정되지 않아 버리고 다음에 다시 푼다.
         */
        const val SAMPLES_AT_ONCE = 8L * 30 * SpeechAudio.SAMPLE_RATE_HZ

        val ASK_AGAIN = 5.seconds
    }
}
