package app.malgyeol.feature.recording

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.malgyeol.core.audio.capture.CapturePhase
import app.malgyeol.core.audio.recorder.RecorderState
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 녹음하는 동안 프로세스와 마이크를 붙잡아 두는 자리. 녹음 자체는 [RecordingCoordinator] 가 한다.
 *
 * 죽은 뒤 시스템이 되살려도 백그라운드에서는 마이크를 열 수 없으므로 다시 시작을 청하지 않는다.
 */
@AndroidEntryPoint
class RecordingService : LifecycleService() {
    @Inject lateinit var recorder: RecordingCoordinator
    @Inject lateinit var notifications: RecordingNotification

    private var hasStarted = false
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "malgyeol:recording")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> startRecording(intent)
            ACTION_PAUSE -> recorder.pause()
            ACTION_RESUME -> recorder.resume()
            ACTION_BOOKMARK -> recorder.addBookmark()
            ACTION_STOP -> recorder.stop()
        }
        if (!hasStarted) stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun startRecording(intent: Intent) {
        if (hasStarted) return
        try {
            ServiceCompat.startForeground(
                this, RecordingNotification.ID, notifications.build(recorder.state.value, elapsedMillis = 0),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (e: SecurityException) {
            return recorder.rejectStart(e)
        } catch (e: IllegalStateException) {
            return recorder.rejectStart(e)
        }
        hasStarted = true
        recorder.begin(if (intent.hasExtra(EXTRA_FOLDER)) intent.getLongExtra(EXTRA_FOLDER, 0) else null)
        lifecycleScope.launch { recorder.state.collect(::follow) }
        lifecycleScope.launch {
            // 표본이 들어오는 동안만 CPU 를 깨워 둔다. 일시정지한 채 잊어도 배터리를 쓰지 않는다.
            recorder.state.map { it is RecorderState.Active && it.status.phase != CapturePhase.PAUSED }
                .distinctUntilChanged()
                .collect(::holdWakeLock)
        }
    }

    private fun follow(state: RecorderState) {
        if (state is RecorderState.Idle) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            notifications.showOutcome(state.outcome)
            stopSelf()
        } else {
            getSystemService(NotificationManager::class.java)
                .notify(RecordingNotification.ID, notifications.build(state, recorder.meter.value.elapsedMillis))
        }
    }

    // 몇 시간짜리 녹음이 정상이라 시간 제한을 두지 않는다. 끝나거나 멈추면, 늦어도 onDestroy 에서 놓는다.
    @SuppressLint("WakelockTimeout", "Wakelock")
    private fun holdWakeLock(hold: Boolean) {
        if (hold && !wakeLock.isHeld) wakeLock.acquire()
        if (!hold && wakeLock.isHeld) wakeLock.release()
    }

    override fun onDestroy() {
        holdWakeLock(false)
        super.onDestroy()
    }

    companion object {
        internal const val ACTION_START = "app.malgyeol.recording.START"
        internal const val ACTION_PAUSE = "app.malgyeol.recording.PAUSE"
        internal const val ACTION_RESUME = "app.malgyeol.recording.RESUME"
        internal const val ACTION_BOOKMARK = "app.malgyeol.recording.BOOKMARK"
        internal const val ACTION_STOP = "app.malgyeol.recording.STOP"
        private const val EXTRA_FOLDER = "folder"

        internal fun intent(context: Context, action: String) =
            Intent(context, RecordingService::class.java).setAction(action)

        internal fun start(context: Context, folderId: Long?) {
            val intent = intent(context, ACTION_START)
            if (folderId != null) intent.putExtra(EXTRA_FOLDER, folderId)
            context.startForegroundService(intent)
        }
    }
}
