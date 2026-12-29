package app.malgyeol.feature.recording

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import app.malgyeol.core.audio.capture.CapturePhase
import app.malgyeol.core.audio.recorder.RecorderState
import app.malgyeol.core.audio.recorder.RecorderState.Outcome
import app.malgyeol.core.common.clockText
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import app.malgyeol.core.ui.R as UiR

/** 녹음 알림. 잠금화면에서도 내용과 단추가 그대로 보인다. */
@Singleton
class RecordingNotification @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            channel(CHANNEL_ONGOING, R.string.recording_channel_ongoing, NotificationManager.IMPORTANCE_LOW),
        )
        manager.createNotificationChannel(
            channel(CHANNEL_ALERT, R.string.recording_channel_alert, NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    private fun channel(id: String, @StringRes name: Int, importance: Int) =
        NotificationChannel(id, context.getString(name), importance).apply { setShowBadge(false) }

    fun build(state: RecorderState, elapsedMillis: Long): Notification {
        val active = state as? RecorderState.Active
        val isRunning = active?.status?.phase == CapturePhase.RECORDING && !active.isStopping
        val builder = NotificationCompat.Builder(context, CHANNEL_ONGOING)
            .setSmallIcon(UiR.drawable.ic_mic_fill)
            .setContentTitle(context.getString(active.headline()))
            .setContentText(active?.title)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setRequestPromotedOngoing(true)
            .setContentIntent(openApp())
        if (isRunning) {
            // 시계는 시스템이 돌린다. 매초 알림을 다시 만들지 않는다.
            builder.setUsesChronometer(true).setShowWhen(true).setWhen(System.currentTimeMillis() - elapsedMillis)
        } else {
            builder.setShowWhen(false).setSubText(clockText(elapsedMillis)).setShortCriticalText(clockText(elapsedMillis))
        }
        if (active != null && !active.isStopping) {
            if (active.status.phase == CapturePhase.PAUSED) {
                builder.addAction(UiR.drawable.ic_mic, R.string.recording_resume, RecordingService.ACTION_RESUME)
            } else {
                builder.addAction(UiR.drawable.ic_pause, R.string.recording_pause, RecordingService.ACTION_PAUSE)
            }
            builder.addAction(UiR.drawable.ic_bookmark_add, R.string.recording_bookmark, RecordingService.ACTION_BOOKMARK)
            builder.addAction(UiR.drawable.ic_stop, R.string.recording_stop, RecordingService.ACTION_STOP)
        }
        return builder.build()
    }

    /** 사용자가 끝내지 않은 녹음만 따로 알린다. 화면을 안 보고 있었을 수 있기 때문이다. */
    fun showOutcome(outcome: Outcome?) {
        val message = (outcome as? Outcome.Saved)?.reason?.message() ?: return
        val isAllowed = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!isAllowed) return
        val body = context.getString(message)
        manager.notify(
            ALERT_ID,
            NotificationCompat.Builder(context, CHANNEL_ALERT)
                .setSmallIcon(UiR.drawable.ic_warning)
                .setContentTitle(context.getString(R.string.recording_ended_title))
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build(),
        )
    }

    private fun NotificationCompat.Builder.addAction(icon: Int, @StringRes label: Int, action: String) = addAction(
        icon,
        context.getString(label),
        PendingIntent.getService(context, 0, RecordingService.intent(context, action), PendingIntent.FLAG_IMMUTABLE),
    )

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context, 0,
        checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)),
        PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val ID = 1
        private const val ALERT_ID = 2
        private const val CHANNEL_ONGOING = "recording"
        private const val CHANNEL_ALERT = "recording_alert"
    }
}
