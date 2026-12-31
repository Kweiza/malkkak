package app.malgyeol.core.processing

import android.content.Context
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.VerifiedModels
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.Serializable
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 전사를 시작할 때마다 고르는 것. */
data class StartChoice(val style: TranscriptStyle, val usesWords: Boolean = true) : Serializable

/**
 * 다시 전사해도 끝내지 못할 것이 뻔해 시작하지 않았다. 앞서 만든 글은 그대로다.
 *
 * @property shortBytes 더 비워야 할 크기. 공간이 모자랄 때만 있다.
 */
data class StartRefusal(val failure: EngineFailure, val shortBytes: Long = 0)

/**
 * 화면과 녹음기가 처리를 시키는 자리. 줄을 세우고 서비스를 깨울 뿐, 돌리는 것은 [ProcessingService] 와 [ProcessingJob] 이다.
 *
 * 저장공간이 꽉 차 줄을 세우지 못하면 [EditRunner] 가 알린다. 앱을 볼 때마다 하는 일만은 말없이 다음으로 미룬다.
 */
@Singleton
class Processing @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val repository: ProcessingRepository,
    private val settings: ProcessingSettings,
    private val models: VerifiedModels,
    private val power: PowerMonitor,
    private val charger: ChargerWait,
    private val handover: QueueHandover,
    private val leftBehind: LeftBehind,
    private val headStart: HeadStart,
    private val notifications: ProcessingNotification,
    private val edits: EditRunner,
    private val maker: SpeechAudioMaker,
    private val files: RecordingFiles,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    /**
     * 처음부터 전사한다. 앞서 만든 결과가 있으면 지운다. [choice] 에 없는 것은 설정에서 고른 것을 쓴다.
     *
     * 지울 것이 있는데 모델이 없거나 전사할 소리를 만들 수 없으면 아무것도 하지 않고 [onRefused] 를 부른다. 처음 하는 전사는 잃을 것이 없어
     * 그대로 줄을 세운다. 확인한 뒤에 공간이 줄면 처리기가 다시 보고 실패로 끝내며, 그때 앞서 만든 것은 이미 없다.
     */
    fun start(recordingId: String, choice: StartChoice, onRefused: (StartRefusal) -> Unit) = edits.launch {
        submit {
            // 앞선 프로세스가 남긴 소리를 치운 뒤에 본다. 곧 지울 것을 믿고 공간을 넘겨짚지 않는다.
            val hasResult = repository.observeStatus(recordingId).first() != ProcessingStatus.None
            val refusal = if (hasResult) refusalOf(recordingId) else null
            if (refusal != null) return@submit onRefused(refusal)
            val options = settings.defaults.first().toOptions()
            repository.enqueue(recordingId, options.copy(style = choice.style, usesWords = choice.usesWords), now())
        }
    }

    /** 처리기에서 실패할 것을 미리 본다. 공간은 처리기가 소리를 만들 때와 같은 규칙으로 센다. */
    private suspend fun refusalOf(recordingId: String): StartRefusal? = withContext(io) {
        if (models.find(ModelRole.TRANSCRIPTION) == null) return@withContext StartRefusal(EngineFailure.MODEL_MISSING)
        try {
            val shortBytes = maker.shortBytes(files.audio(recordingId), files.speech(recordingId))
            if (shortBytes > 0) StartRefusal(EngineFailure.STORAGE_FULL, shortBytes) else null
        } catch (e: EngineException) {
            StartRefusal(e.failure)
        }
    }

    /** 녹음이 끝난 것과 앱을 연 것이 겹쳐도 같은 녹음을 두 번 세우지 않는다. */
    private val deciding = Mutex()

    /** 녹음하는 동안 부르고, 끝나면 취소한다. 켜 두었으면 정해진 앞부분을 미리 처리한다. */
    suspend fun whileRecording(recordingId: String) = headStart.follow(recordingId)

    /** 녹음이 끝났다. 저절로 전사하기로 했으면 시작하거나 모델이나 충전기를 기다린다. 녹음하는 동안 미리 한 것이 있으면 거기서 잇는다. */
    fun onRecorded(recordingId: String) = edits.launch { submit { deciding.withLock { decide(recordingId) } } }

    /**
     * 되살렸거나 쓰지 못해 끝난 녹음이다. 저절로 전사하지는 않지만, 녹음하는 동안 미리 하던 것이 있으면 녹음이 끝났을 때와 똑같이 정한다.
     */
    fun decideHeadStarts() = continueQuietly { decideLeft() }

    /**
     * 전사 모델을 기다리던 녹음을, 더 기다릴 까닭이 없어질 때마다 다시 정한다. 모델이 준비됐거나, 저절로 전사하기를 껐을 때다.
     *
     * 앱이 떠 있는 내내 부르고 끝나지 않는다. 모델은 화면이 없을 때도 준비된다. 시스템이 받기를 이으려고 앱을 띄우기도 한다.
     */
    suspend fun decideWhenModelIsReady() =
        combine(models.observe(ModelRole.TRANSCRIPTION), settings.autoTranscription) { model, choice ->
            model != null || choice == AutoTranscription.OFF
        }.distinctUntilChanged().filter { it }.collect {
            // 모델이 없는 것을 보고 적는 사이에 준비됐을 수 있다. 다 적은 뒤에 본다.
            if (deciding.withLock { repository.undecided() }.isNotEmpty()) decideHeadStarts()
        }

    private suspend fun decideLeft() = deciding.withLock { repository.undecided().forEach { decide(it) } }

    /** 그 사이에 저절로 하지 않기로 바꿨으면 멈춰 둔다. 미리 한 것이 있으면 사용자가 이어서 할 때 저장한 자리부터 간다. */
    private suspend fun decide(recordingId: String) {
        val options = settings.defaults.first().toOptions()
        val plan = planFor(settings.autoTranscription.first(), hasModel(), power.power.first())
        when {
            plan == AutoPlan.NOTHING -> repository.cancel(recordingId, now())
            !headStart.hasStarted(recordingId, options) -> repository.enqueue(recordingId, options, now(), plan.waitsFor)
            plan.waitsFor != null -> repository.hold(recordingId, plan.waitsFor, now())
            else -> repository.resume(recordingId, now())
        }
    }

    /** 멈췄거나 실패했거나 취소한 것을 저장한 자리부터 잇는다. */
    fun resume(recordingId: String) = edits.launch { submit { repository.resume(recordingId, now()) } }

    /** 글만 있는 녹음의 화자를 나눈다. 다 나누면 그 글에 고친 것이 지워진다. */
    fun separateSpeakers(recordingId: String) = edits.launch { submit { repository.requeueDiarization(recordingId, now()) } }

    /** 저장한 자리는 남는다. 저절로 할지 정하는 도중이면 다 정한 뒤에 멈춘다. 그러지 않으면 멈춘 것을 다시 줄에 세울 수 있다. */
    fun cancel(recordingId: String) = edits.launch { deciding.withLock { repository.cancel(recordingId, now()) } }

    /** 화면이 앞에 나왔다. 앱이 죽거나 시간이 다 되어 멈춘 일이 있으면 잇는다. */
    fun onAppVisible() {
        notifications.clearSettled()
        continueQuietly {
            repository.requeueTimeLimited(now())
            decideLeft()
        }
    }

    private fun continueQuietly(change: suspend () -> Unit) {
        scope.launch { edits.quietly { submit(change) } }
    }

    /** 화자 나누기 모델은 없어도 시작한다. 글은 남고 화자만 나누지 못한다. */
    private suspend fun hasModel(): Boolean = models.observe(ModelRole.TRANSCRIPTION).first() != null

    private suspend fun submit(change: suspend () -> Unit) {
        leftBehind.settle()
        change()
        // 시스템이 맡아 둔 작업은 앱을 강제 종료하면 사라진다. 기다리는 것이 있는데 없어졌으면 다시 맡긴다.
        if (repository.nextHeld(PauseReason.CHARGER) != null) charger.schedule()
        // 화면을 끈 사이에 모델이 준비됐거나 그새 다른 앱으로 갔으면 서비스를 시작할 수 없다.
        if (repository.next() != null && !ProcessingService.start(context)) handover.schedule()
    }

    private fun now() = System.currentTimeMillis()
}
