package app.malgyeol.core.processing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.ui.canNotify
import app.malgyeol.core.ui.openAppIntent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import app.malgyeol.core.ui.R as UiR

/** 처리 알림. 녹음 제목과 전사한 글은 넣지 않는다. */
@Singleton
class ProcessingNotification @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.processing_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
    }

    /** [status] 가 null 이면 준비하는 중이다. */
    fun build(status: ProcessingStatus?): Notification {
        val unfinished = status as? ProcessingStatus.Unfinished
        val percent = ((unfinished?.progress ?: 0f) * 100).roundToInt()
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(UiR.drawable.ic_text)
            .setContentTitle(context.getString(title(unfinished)))
            .setContentText((status as? ProcessingStatus.Paused)?.let { context.getString(it.reason.message()) })
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, percent, unfinished == null || percent == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(context.openAppIntent())
            .build()
    }

    private fun title(status: ProcessingStatus.Unfinished?): Int = when {
        status == null -> R.string.processing_preparing
        status is ProcessingStatus.Paused -> R.string.processing_paused
        status.stage == RunStage.TRANSCRIBE -> R.string.processing_transcribing
        else -> R.string.processing_diarizing
    }

    fun showTimeLimit() {
        if (!context.canNotify()) return
        val body = context.getString(PauseReason.TIME_LIMIT.message())
        manager.notify(
            TIME_LIMIT_ID,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(UiR.drawable.ic_text)
                .setContentTitle(context.getString(R.string.processing_paused))
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(context.openAppIntent())
                .build(),
        )
    }

    companion object {
        const val ID = 10
        private const val TIME_LIMIT_ID = 11
        private const val CHANNEL = "processing"
    }
}

/** 왜 쉬는지. 화면과 알림이 같은 말을 쓴다. */
fun PauseReason.message(): Int = when (this) {
    PauseReason.HEAT -> R.string.processing_paused_heat
    PauseReason.RECORDING -> R.string.processing_paused_recording
    PauseReason.TIME_LIMIT -> R.string.processing_paused_time_limit
    PauseReason.INTERRUPTED -> R.string.processing_paused_interrupted
}
