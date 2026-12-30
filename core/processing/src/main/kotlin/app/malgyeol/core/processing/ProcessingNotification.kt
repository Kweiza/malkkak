package app.malgyeol.core.processing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.ui.ProgressNotification
import app.malgyeol.core.ui.canNotify
import app.malgyeol.core.ui.isAppVisible
import app.malgyeol.core.ui.openAppIntent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.Flow
import app.malgyeol.core.ui.R as UiR

/** 처리 알림. 녹음 제목과 전사한 글은 넣지 않는다. */
@Singleton
class ProcessingNotification @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    /** 앱을 마지막으로 본 뒤로 끝나거나 멈춘 녹음마다 그 마지막 모습. 알림 하나에 모아 적는다. */
    private val unseen = mutableMapOf<String, Settled>()

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.processing_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULT, context.getString(R.string.processing_channel_result), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    private val service = ProgressNotification(manager, ID)
    private val job = ProgressNotification(manager, JOB_ID)

    /** 처리 서비스의 진행 알림을 이어서 고친다. 취소되면 거둔다. */
    suspend fun followInService(statuses: Flow<Map<String, ProcessingStatus>>) = service.follow(statuses, ::build)

    /** 시스템의 작업이 돌리는 동안의 진행 알림을 이어서 고친다. 겹쳐 도는 작업은 알림 하나를 함께 쓴다. 보일 것이 같다. */
    suspend fun followInJob(statuses: Flow<Map<String, ProcessingStatus>>) = job.follow(statuses, ::build)

    private fun build(all: Map<String, ProcessingStatus>): Notification = build(all.values.firstOrNull { it.isAtWork() })

    /** [status] 가 null 이면 준비하는 중이다. */
    fun build(status: ProcessingStatus?): Notification {
        val unfinished = status as? ProcessingStatus.Unfinished
        val percent = ((unfinished?.progress ?: 0f) * 100).roundToInt()
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(UiR.drawable.ic_text)
            .setContentTitle(context.getString(unfinished?.title() ?: R.string.processing_preparing))
            .setContentText((status as? ProcessingStatus.Paused)?.let { context.getString(it.reason.message()) })
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, percent, unfinished == null || percent == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(context.openAppIntent())
            .build()
    }

    fun showTimeLimit() = show(TIME_LIMIT_ID, R.string.processing_paused, context.getString(PauseReason.TIME_LIMIT.message()))

    /** 녹음 하나가 끝나거나 멈췄다. 화면을 보고 있으면 거기 보이므로 알리지 않는다. */
    @Synchronized
    fun showSettled(recordingId: String, settled: Settled) {
        if (isAppVisible()) return
        unseen[recordingId] = settled
        val (title, body) = settledText(unseen.values.groupingBy { it }.eachCount(), context.resources)
        show(SETTLED_ID, title, body)
    }

    /** 앱을 열어 봤다. */
    @Synchronized
    fun clearSettled() {
        unseen.clear()
        manager.cancel(SETTLED_ID)
        manager.cancel(TIME_LIMIT_ID)
    }

    private fun show(id: Int, @StringRes title: Int, body: String?) {
        if (!context.canNotify()) return
        manager.notify(
            id,
            NotificationCompat.Builder(context, CHANNEL_RESULT)
                .setSmallIcon(UiR.drawable.ic_text)
                .setContentTitle(context.getString(title))
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(context.openAppIntent())
                .build(),
        )
    }

    companion object {
        const val ID = 10
        const val JOB_ID = 12
        private const val TIME_LIMIT_ID = 11
        private const val SETTLED_ID = 13
        private const val CHANNEL = "processing"
        private const val CHANNEL_RESULT = "processing_result"
    }
}

/** 충전기나 사용자를 기다리는 것이 아니라 지금 처리기가 쥐고 있다. */
private fun ProcessingStatus.isAtWork(): Boolean = when (this) {
    is ProcessingStatus.Running -> true
    is ProcessingStatus.Paused -> reason == PauseReason.HEAT || reason == PauseReason.RECORDING
    else -> false
}

/** 제목과 본문. 개수만 적는다. 녹음 제목과 전사한 글은 잠금 화면에 보일 수 있어 넣지 않는다. */
internal fun settledText(counts: Map<Settled, Int>, resources: Resources): Pair<Int, String?> {
    fun line(settled: Settled, text: Int): String? = counts[settled]?.let { resources.getQuantityString(text, it, it) }
    val title = when {
        Settled.DONE in counts || Settled.DONE_WITHOUT_SPEAKERS in counts -> R.string.processing_done
        Settled.FAILED in counts -> R.string.processing_failed
        else -> R.string.processing_waits_for_charger
    }
    val lines = listOfNotNull(
        line(Settled.DONE, R.plurals.processing_done_count),
        line(Settled.DONE_WITHOUT_SPEAKERS, R.plurals.processing_done_without_speakers_count),
        line(Settled.FAILED, R.plurals.processing_failed_count),
        line(Settled.WAITS_FOR_CHARGER, R.plurals.processing_waiting_count),
    )
    return title to lines.joinToString("\n")
}
