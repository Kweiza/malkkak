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
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.ui.canNotify
import app.malgyeol.core.ui.isAppVisible
import app.malgyeol.core.ui.openAppIntent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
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

    /** 진행 알림을 [id] 자리에 이어서 고친다. */
    suspend fun follow(statuses: Flow<Map<String, ProcessingStatus>>, id: Int) = statuses.conflate().collect { all ->
        manager.notify(id, build(all.values.firstOrNull { it.isAtWork() }))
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
        Settled.DONE in counts -> R.string.processing_done
        Settled.FAILED in counts -> R.string.processing_failed
        else -> R.string.processing_paused
    }
    val lines = listOfNotNull(
        line(Settled.DONE, R.plurals.processing_done_count),
        line(Settled.FAILED, R.plurals.processing_failed_count),
        line(Settled.WAITS_FOR_CHARGER, R.plurals.processing_waiting_count),
    )
    return title to lines.joinToString("\n")
}

fun TranscriptStyle.label(): Int = when (this) {
    TranscriptStyle.VERBATIM -> R.string.processing_style_verbatim
    TranscriptStyle.CLEAN -> R.string.processing_style_clean
}

/** 왜 쉬는지. 화면과 알림이 같은 말을 쓴다. */
fun PauseReason.message(): Int = when (this) {
    PauseReason.HEAT -> R.string.processing_paused_heat
    PauseReason.RECORDING -> R.string.processing_paused_recording
    PauseReason.TIME_LIMIT -> R.string.processing_paused_time_limit
    PauseReason.INTERRUPTED -> R.string.processing_paused_interrupted
    PauseReason.CHARGER -> R.string.processing_paused_charger
}
