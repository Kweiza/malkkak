package app.malgyeol.feature.transcript.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.isBusy
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.RecordingRepository
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * 재생기. 화면이 꺼지거나 다른 앱으로 가도 이어서 들을 수 있게 미디어 서비스에 둔다.
 *
 * 밖에서는 녹음 id 만 받는다. 실제 파일 자리는 여기서만 안다.
 */
@OptIn(UnstableApi::class) // 세션과 재생기를 만드는 표준 길인데 Media3 가 아직 「불안정」으로 표시해 두었다.
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {
    @Inject lateinit var files: RecordingFiles
    @Inject lateinit var recordings: RecordingRepository
    @Inject lateinit var recorder: Recorder

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession

    override fun onCreate() {
        super.onCreate()
        val speech = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(speech, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        session = MediaSession.Builder(this, player).setCallback(FileResolver()).build()
        // 재생 소리가 녹음에 섞이지 않게 한다.
        scope.launch { recorder.state.collect { if (it.isBusy) player.pause() } }
        stopWhenDeleted(player)
    }

    /** 어느 화면에서 지웠든, 화면이 없어도 지운 녹음의 소리는 멈춘다. */
    private fun stopWhenDeleted(player: Player) {
        val loaded = MutableStateFlow<String?>(null)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                loaded.value = mediaItem?.mediaId
            }
        })
        scope.launch {
            loaded.collectLatest { id ->
                if (id == null) return@collectLatest
                recordings.awaitRemoved(id)
                player.stop()
                player.clearMediaItems()
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    override fun onDestroy() {
        scope.cancel()
        session.player.release()
        session.release()
        super.onDestroy()
    }

    private inner class FileResolver : MediaSession.Callback {
        /** 이 앱의 화면과 시스템(알림, 잠금화면)만 붙을 수 있다. 녹음 제목이 다른 앱에 새지 않는다. */
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult =
            if (controller.packageName == packageName || controller.isTrusted) {
                super.onConnect(session, controller)
            } else {
                MediaSession.ConnectionResult.reject()
            }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = Futures.immediateFuture(
            mediaItems.map { it.buildUpon().setUri(Uri.fromFile(files.audio(it.mediaId))).build() },
        )
    }
}
