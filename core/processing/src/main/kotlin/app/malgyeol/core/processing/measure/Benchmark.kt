package app.malgyeol.core.processing.measure

import android.content.Context
import android.os.Build
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.inference.DiarizationEngine
import app.malgyeol.core.inference.DiarizationRequest
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.TranscriptionRequest
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.processing.EngineTurn
import app.malgyeol.core.processing.PowerMonitor
import app.malgyeol.core.processing.ProcessingGate
import app.malgyeol.core.processing.ProcessingSettings
import app.malgyeol.core.processing.R
import app.malgyeol.core.processing.SpeechAudioMaker
import app.malgyeol.core.processing.Transcriber
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface BenchmarkAudio {
    /** 앱에 든 공개 음성. 정답이 있어 CER 도 잰다. */
    data object Sample : BenchmarkAudio

    /** 사용자의 녹음. 앞의 [Benchmark.MAX_SECONDS] 까지만 쓴다. */
    data class Recording(val id: String) : BenchmarkAudio
}

enum class BenchmarkProblem { BUSY, RECORDING, HEAT, BATTERY, MODEL_MISSING }

class BenchmarkException(val problem: BenchmarkProblem) : Exception(problem.name)

/**
 * 처리와 같은 엔진을 같은 설정으로 한 번 돌려 잰다. 결과는 DB 에 넣지 않고 받아 적은 글은 돌려주지 않는다.
 *
 * 전사하는 중이거나 녹음하는 중에는 하지 않는다. 함께 돌면 둘 다 느려져 잰 값을 믿을 수 없다.
 */
class Benchmark @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val models: VerifiedModels,
    private val settings: ProcessingSettings,
    private val transcriber: Transcriber,
    private val diarizationEngine: DiarizationEngine,
    private val meter: EngineMeter,
    private val turn: EngineTurn,
    private val gate: ProcessingGate,
    private val power: PowerMonitor,
    private val maker: SpeechAudioMaker,
    private val files: RecordingFiles,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /**
     * @param onProgress 지금 하는 단계와 그 안에서의 0~1.
     * @throws BenchmarkException 할 수 없거나, 하는 도중에 할 수 없게 됐을 때.
     */
    suspend fun run(audio: BenchmarkAudio, onProgress: (RunStage, Float) -> Unit): BenchmarkReport {
        // 녹음하는 동안에는 미리 하기가 엔진을 쥐고 있을 수 있다. 바쁘다고 하기 전에 녹음하는 중인 것을 말한다.
        gate.blockedBy.first()?.let { throw BenchmarkException(it.toProblem()) }
        if (!turn.mutex.tryLock()) throw BenchmarkException(BenchmarkProblem.BUSY)
        val folder = File(context.cacheDir, "benchmark")
        try {
            return coroutineScope {
                val watcher = launch { throw BenchmarkException(checkNotNull(gate.blockedBy.first { it != null }).toProblem()) }
                measure(audio, folder, onProgress).also { watcher.cancel() }
            }
        } finally {
            folder.deleteRecursively()
            turn.mutex.unlock()
        }
    }

    private suspend fun measure(audio: BenchmarkAudio, folder: File, onProgress: (RunStage, Float) -> Unit): BenchmarkReport {
        val speechModel = models.find(ModelRole.TRANSCRIPTION) ?: throw BenchmarkException(BenchmarkProblem.MODEL_MISSING)
        val speakerModel = models.find(ModelRole.DIARIZATION)
        val startedAt = System.currentTimeMillis()
        val before = power.power.first()
        val speech = prepare(audio, folder)

        val defaults = settings.defaults.first().toOptions()
        val text = StringBuilder()
        val transcription = follow(
            transcriber.transcribe(
                TranscriptionRequest(
                    speechModel, speech,
                    // 앱에 든 소리는 한국어다. 다른 말로 풀면 정답과 견줄 수 없다.
                    if (audio is BenchmarkAudio.Sample) "ko" else defaults.language, defaults.style,
                    rehearsMissed = defaults.rehearsMissed,
                ),
            ),
            speechModel, speech, { onProgress(RunStage.TRANSCRIBE, it) },
        ) { pieces -> if (audio is BenchmarkAudio.Sample) pieces.forEach { text.append(it.text).append(' ') } }
        val diarization = speakerModel?.let { model ->
            follow(diarizationEngine.diarize(DiarizationRequest(model, speech)), model, speech, { onProgress(RunStage.DIARIZE, it) }) {}
        }
        return BenchmarkReport(
            startedAtMillis = startedAt,
            appVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(),
            device = thisDevice(),
            isSample = audio is BenchmarkAudio.Sample,
            seconds = SpeechAudio.samplesToMillis(speech.totalSamples) / 1000.0,
            batteryPercentBefore = before.percent,
            batteryPercentAfter = power.power.first().percent,
            wasPlugged = before.isPlugged,
            transcription = transcription,
            diarization = diarization,
            characterErrors = if (audio is BenchmarkAudio.Sample) characterErrors(reference(), text.toString()) else null,
        )
    }

    private suspend fun prepare(audio: BenchmarkAudio, folder: File): SpeechAudio = withContext(io) {
        folder.deleteRecursively()
        folder.mkdirs()
        val source = when (audio) {
            is BenchmarkAudio.Recording -> files.audio(audio.id)
            BenchmarkAudio.Sample -> File(folder, "sample.wav").also { copy ->
                context.resources.openRawResource(R.raw.benchmark_speech).use { from -> copy.outputStream().use(from::copyTo) }
            }
        }
        maker.make(source, File(folder, "speech16k.wav"), maxSeconds = MAX_SECONDS, checkActive = currentCoroutineContext()::ensureActive)
    }

    private fun reference(): String =
        context.resources.openRawResource(R.raw.benchmark_reference).use { it.readBytes().decodeToString() }

    private suspend fun <T> follow(
        events: Flow<EngineEvent<T>>,
        model: VerifiedModel,
        speech: SpeechAudio,
        onProgress: (Float) -> Unit,
        onOutput: (T) -> Unit,
    ): EngineMeasurement {
        var measurement: EngineMeasurement? = null
        onProgress(0f)
        meter.measure(events, model, startSample = 0) { measurement = it }.collect { event ->
            when (event) {
                is EngineEvent.Chunk -> onOutput(event.output)
                is EngineEvent.Step -> onProgress((event.reachedSample.toFloat() / speech.totalSamples).coerceIn(0f, 1f))
                else -> Unit
            }
        }
        return checkNotNull(measurement) { "엔진이 끝을 알리지 않았다" }
    }

    private fun PauseReason.toProblem() = when (this) {
        PauseReason.HEAT -> BenchmarkProblem.HEAT
        PauseReason.CHARGER -> BenchmarkProblem.BATTERY
        else -> BenchmarkProblem.RECORDING
    }

    private fun thisDevice() = DeviceInfo(
        Build.MANUFACTURER, Build.MODEL, "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}",
        Build.VERSION.RELEASE, Build.VERSION.SDK_INT, Runtime.getRuntime().availableProcessors(),
    )

    companion object {
        /** 화면을 켜 두고 기다릴 만한 길이. 긴 녹음의 성능은 이것으로 어림하지 않는다. */
        const val MAX_SECONDS = 300
    }
}
