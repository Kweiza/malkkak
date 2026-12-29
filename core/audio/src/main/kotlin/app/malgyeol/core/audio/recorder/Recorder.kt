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

    /** [positionMillis] 에 메모를 남긴다. 메모를 쓰기 시작한 때의 위치를 준다. */
    fun addMemo(text: String, positionMillis: Long)

    /** 아직 저장하지 않은 메모. 알림에서 끝내거나 저절로 끝나면 이대로 남긴다. 그만 쓰면 빈 글을 준다. */
    fun draftMemo(text: String, positionMillis: Long)

    fun acknowledge()
}

/** 녹음이 돌고 있거나 막 시작하려는 참이다. 재생처럼 마이크에 섞일 일을 막을 때 본다. */
val RecorderState.isBusy: Boolean get() = this !is RecorderState.Idle
