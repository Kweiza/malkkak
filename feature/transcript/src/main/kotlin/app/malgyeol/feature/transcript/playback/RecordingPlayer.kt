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
    val positionMillis: Long = 0,
    val speed: Float = 1f,
    val hasFailed: Boolean = false,
)

/** 화면 하나가 녹음 하나를 듣는 손잡이. 재생 자체는 [PlaybackService] 가 한다. 메인 스레드에서만 쓴다. */
class RecordingPlayer(context: Context, private val recordingId: String, scope: CoroutineScope) {
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var controller: MediaController? = null
    private val connection = MediaController.Builder(
        context, SessionToken(context, ComponentName(context, PlaybackService::class.java)),
    ).buildAsync()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = publish()

        override fun onPlayerError(error: PlaybackException) = _state.update { it.copy(hasFailed = true) }
    }

    init {
        connection.addListener(
            {
                if (connection.isCancelled) return@addListener
                controller = connection.get().also { it.addListener(listener) }
                publish()
            },
            ContextCompat.getMainExecutor(context),
        )
        scope.launch {
            // 재생하는 동안만 위치를 묻는다.
            state.map { it.isPlaying }.distinctUntilChanged().collectLatest { isPlaying ->
                while (isPlaying) {
                    publish()
                    delay(POSITION_INTERVAL_MILLIS)
                }
            }
        }
    }

    /** 다른 녹음이 이미 재생 중이면 그대로 두고, 사용자가 재생을 누를 때 이 녹음으로 바꾼다. */
    private val isLoaded: Boolean get() = controller?.currentMediaItem?.mediaId == recordingId

    fun playOrPause(title: String) {
        val player = controller ?: return
        if (isLoaded && player.isPlaying) return player.pause()
        load(player, title)
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.play()
    }

    fun seekTo(positionMillis: Long, title: String) {
        val player = controller ?: return
        load(player, title)
        player.seekTo(positionMillis)
    }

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

    private fun load(player: MediaController, title: String) {
        if (isLoaded && !_state.value.hasFailed) return
        _state.update { it.copy(hasFailed = false) }
        player.setMediaItem(
            MediaItem.Builder()
                .setMediaId(recordingId)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
                .build(),
        )
        player.prepare()
    }

    private fun publish() {
        val player = controller ?: return
        _state.update {
            it.copy(
                isReady = true,
                isPlaying = isLoaded && player.isPlaying,
                positionMillis = if (isLoaded) player.currentPosition else 0,
                speed = player.playbackParameters.speed,
            )
        }
    }

    private companion object {
        const val POSITION_INTERVAL_MILLIS = 50L
    }
}
