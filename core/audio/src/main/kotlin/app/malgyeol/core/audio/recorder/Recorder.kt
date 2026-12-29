package app.malgyeol.core.audio.recorder

import app.malgyeol.core.audio.capture.CaptureMeter
import app.malgyeol.core.audio.capture.CaptureStatus
import app.malgyeol.core.audio.capture.StopReason
import app.malgyeol.core.audio.device.Microphone
import kotlinx.coroutines.flow.StateFlow

enum class StartFailure { STORAGE_FULL, MICROPHONE_UNAVAILABLE, NOT_ALLOWED }

sealed interface RecorderState {
    /** @property outcome 바로 앞의 녹음이 어떻게 끝났는지. 화면이 확인하면 [Recorder.acknowledge] 로 지운다. */
    data class Idle(val outcome: Outcome? = null) : RecorderState

    data object Starting : RecorderState

    data class Active(
        val recordingId: String,
        val title: String,
        val status: CaptureStatus,
        /** 지금 고른 마이크. null 이면 시스템이 정한다. */
        val microphone: Microphone?,
        val isStopping: Boolean = false,
    ) : RecorderState

    sealed interface Outcome {
        data class Saved(val recordingId: String, val reason: StopReason) : Outcome

        /** 소리가 한 표본도 들어오기 전에 끝나 남길 것이 없다. */
        data object Empty : Outcome
        data class NotStarted(val failure: StartFailure) : Outcome
    }
}

/**
 * 녹음하면서 쓰는 메모.
 *
 * @property startedAtMillis 쓰기 시작한 때. 녹음과 이것이 같으면 같은 메모다. 몇 번을 저장해도 하나만 남고 글은 마지막 것이다.
 */
data class Memo(val recordingId: String, val positionMillis: Long, val startedAtMillis: Long, val text: String = "")

/**
 * 앱 전체에 하나뿐인 녹음기.
 *
 * 녹음 화면, 알림, 목록이 같은 상태를 본다. 녹음은 화면이 아니라 포그라운드 서비스에 산다.
 */
interface Recorder {
    val state: StateFlow<RecorderState>
    val meter: StateFlow<CaptureMeter>

    /** 화면이 보이는 동안에만 부른다. 백그라운드에서는 마이크 서비스를 시작할 수 없다. */
    fun start(folderId: Long?)
    fun pause()
    fun resume()
    fun stop()
    fun selectMicrophone(microphone: Microphone)

    /** 지금 위치에 북마크를 남긴다. */
    fun addBookmark()

    /** 쓰고 있는 메모. 녹음이 끝난 뒤에도 있으면 끝내 적지 못한 것이다. 화면이 쓰던 글을 보이고 다시 저장하게 한다. */
    val memo: StateFlow<Memo?>

    /** 쓰던 메모를 맡긴다. 알림에서 끝내거나 저절로 끝나면 이대로 남긴다. 그만 쓰면 null. */
    fun holdMemo(memo: Memo?)

    /** 메모를 남긴다. 녹음이 끝난 뒤에도 된다. @return 적었으면 true. 적지 못했으면 [memo] 로 쥐고 있다. */
    suspend fun addMemo(memo: Memo): Boolean

    fun acknowledge()
}

/** 녹음이 돌고 있거나 막 시작하려는 참이다. 재생처럼 마이크에 섞일 일을 막을 때 본다. */
val RecorderState.isBusy: Boolean get() = this !is RecorderState.Idle
