package app.malgyeol.feature.transcript.playback

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.malgyeol.feature.transcript.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlaybackState(
    val isReady: Boolean = false,
    val isPlaying: Boolean = false,
    val speed: Float = 1f,
    val hasFailed: Boolean = false,
    val repeat: RepeatRange? = null,
)

/** 되풀이해 들을 구간. [endMillis] 를 정하기 전에는 되풀이하지 않는다. */
data class RepeatRange(val startMillis: Long, val endMillis: Long? = null) {
    operator fun contains(positionMillis: Long) = endMillis == null || positionMillis in startMillis..<endMillis
}

/** 구간 반복 단추를 누를 때마다 시작 정하기, 끝 정하기, 그만두기로 넘어간다. 끝이 시작보다 앞이거나 너무 가까우면 시작을 다시 정한다. */
internal fun RepeatRange?.next(positionMillis: Long): RepeatRange? = when {
    this == null -> RepeatRange(positionMillis)
    endMillis != null -> null
    positionMillis < startMillis + SHORTEST_REPEAT_MILLIS -> RepeatRange(positionMillis)
    else -> copy(endMillis = positionMillis)
}

private const val SHORTEST_REPEAT_MILLIS = 500L

/** 화면 하나가 녹음 하나를 듣는 손잡이. 재생 자체는 [PlaybackService] 가 한다. 메인 스레드에서만 쓴다. */
class RecordingPlayer(context: Context, private val recordingId: String, scope: CoroutineScope) {
    /** 알림과 잠금 화면에 나온다. 남이 볼 수 있어 녹음 제목은 넣지 않는다. */
    private val notificationTitle = context.getString(R.string.transcript_playback_title)

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    /** 재생하는 동안 자주 바뀐다. 상태와 섞어 두면 화면 전체가 그때마다 다시 그려진다. */
    private val _position = MutableStateFlow(0L)
    val position: StateFlow<Long> = _position.asStateFlow()

    /** 이 녹음을 불러올 때 시작할 자리. 정하지 않았으면 null. 불러오기 전까지는 재생 위치로 보인다. */
    private var start: Long? = null

    private var controller: MediaController? = null
    private val connection = MediaController.Builder(
        context, SessionToken(context, ComponentName(context, PlaybackService::class.java)),
    ).buildAsync()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            publish()
            // 구간의 끝이 녹음의 끝이면 되돌아가기 전에 재생이 끝나 버린다.
            if (player.playbackState == Player.STATE_ENDED && isLoaded) repeatOrNull()?.let { player.seekTo(it.startMillis) }
        }

        override fun onPlayerError(error: PlaybackException) = _state.update { it.copy(hasFailed = true) }
    }

    init {
        connection.addListener(
            {
                if (connection.isCancelled) return@addListener
                controller = connection.get().also { it.addListener(listener) }
                // 이 녹음을 이미 듣고 있었으면 이어지기 전에 정한 자리로 이제 옮긴다.
                if (isLoaded) start?.let(::startAt)
                publish()
            },
            ContextCompat.getMainExecutor(context),
        )
        scope.launch {
            // 재생하는 동안만 위치를 묻는다.
            state.map { it.isPlaying }.distinctUntilChanged().collectLatest { isPlaying ->
                while (isPlaying) {
                    publish()
                    repeatOrNull()?.let { if (_position.value !in it) controller?.seekTo(it.startMillis) }
                    delay(POSITION_INTERVAL_MILLIS)
                }
            }
        }
    }

    /** 다른 녹음이 이미 재생 중이면 그대로 두고, 사용자가 재생을 누를 때 이 녹음으로 바꾼다. */
    private val isLoaded: Boolean get() = controller?.currentMediaItem?.mediaId == recordingId

    fun playOrPause() {
        val player = controller ?: return
        if (isLoaded && player.isPlaying) return player.pause()
        if (needsLoading) load(player, start ?: 0) else if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.play()
    }

    /** 되풀이하던 구간 밖으로 옮기면 되풀이를 그만둔다. */
    fun seekTo(positionMillis: Long) {
        val player = controller ?: return
        _state.update { if (it.repeat?.contains(positionMillis) == false) it.copy(repeat = null) else it }
        if (needsLoading) load(player, positionMillis) else player.seekTo(positionMillis)
    }

    /** 재생 위치를 옮겨 두기만 한다. 다른 녹음이 재생 중이면 건드리지 않고, 사용자가 재생을 누를 때 여기부터 듣는다. */
    fun startAt(positionMillis: Long) {
        start = positionMillis.takeUnless { isLoaded }
        if (!isLoaded) {
            _position.value = positionMillis
            return
        }
        // 끝까지 들은 뒤에는 멈춘 것이 아니라서, 자리만 옮겨도 소리가 난다.
        if (controller?.playbackState == Player.STATE_ENDED) controller?.pause()
        seekTo(positionMillis)
    }

    fun playFrom(positionMillis: Long) {
        seekTo(positionMillis)
        controller?.play()
    }

    fun nextRepeat() = _state.update { it.copy(repeat = it.repeat.next(_position.value)) }

    fun playRepeating(range: RepeatRange) {
        _state.update { it.copy(repeat = range) }
        playFrom(range.startMillis)
    }

    fun pause() {
        if (isLoaded) controller?.pause()
    }

    fun stopRepeating() = _state.update { it.copy(repeat = null) }

    fun setSpeed(speed: Float) {
        controller?.setPlaybackSpeed(speed)
    }

    /** 녹음이 지워졌을 때. */
    fun stopIfLoaded() {
        if (isLoaded) controller?.run { stop(); clearMediaItems() }
    }

    fun release() {
        controller?.removeListener(listener)
        MediaController.releaseFuture(connection)
    }

    private val needsLoading: Boolean get() = !isLoaded || _state.value.hasFailed

    /** 시작할 자리를 함께 넘긴다. 불러오라고 한 뒤에 따로 옮기면 서비스가 파일을 여는 사이에 그 자리가 지워져 처음부터 나온다. */
    private fun load(player: MediaController, startMillis: Long) {
        _state.update { it.copy(hasFailed = false) }
        start = null
        player.setMediaItem(
            MediaItem.Builder()
                .setMediaId(recordingId)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(notificationTitle).build())
                .build(),
            startMillis,
        )
        player.prepare()
    }

    private fun repeatOrNull(): RepeatRange? = _state.value.repeat?.takeIf { it.endMillis != null }

    private fun publish() {
        val player = controller ?: return
        _position.value = if (isLoaded) player.currentPosition else start ?: 0
        _state.update {
            it.copy(
                isReady = true,
                isPlaying = isLoaded && player.isPlaying,
                speed = player.playbackParameters.speed,
            )
        }
    }

    private companion object {
        const val POSITION_INTERVAL_MILLIS = 50L
    }
}
