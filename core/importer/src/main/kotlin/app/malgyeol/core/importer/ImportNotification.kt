package app.malgyeol.core.importer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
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

/** 가져오는 동안과 끝났을 때의 알림. 파일 이름은 잠금화면에 보일 수 있어 넣지 않는다. */
@Singleton
class ImportNotification @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.import_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
    }

    private val progress = ProgressNotification(manager, ID)

    /** 진행 알림을 줄의 상태에 맞춰 이어서 고친다. 취소되면 거둔다. */
    suspend fun follow(items: Flow<List<ImportItem>>) = progress.follow(items, ::progress)

    fun progress(items: List<ImportItem>): Notification {
        val settled = items.count(ImportItem::isSettled)
        val fraction = items.firstNotNullOfOrNull { it.status as? ImportStatus.Working }?.fraction
        val cancel = PendingIntent.getService(
            context, 0,
            Intent(context, ImportService::class.java).setAction(ImportService.ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val isResting = items.any { it.status == ImportStatus.Resting }
        val builder = if (isResting) {
            base(R.string.import_resting).setContentText(context.getString(R.string.import_resting_body))
        } else {
            base(R.string.import_working)
                .setContentText(
                    if (items.size > 1) context.getString(R.string.import_count, minOf(settled + 1, items.size), items.size) else null,
                )
                .setProgress(100, ((fraction ?: 0f) * 100).roundToInt(), fraction == null)
        }
        return builder
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(UiR.drawable.ic_close, context.getString(UiR.string.ui_cancel), cancel)
            .build()
    }

    /** 앱을 보고 있으면 화면이 이미 알려 준다. */
    fun showResult(items: List<ImportItem>) {
        if (items.isEmpty() || !context.canNotify() || isAppVisible()) return
        val done = items.count { it.status is ImportStatus.Done }
        val cut = items.count { (it.status as? ImportStatus.Done)?.shortfall != null }
        val failed = items.count { it.status is ImportStatus.Failed }
        val resources = context.resources
        val text = listOfNotNull(
            resources.getQuantityString(R.plurals.import_result_done, done, done).takeIf { done > 0 },
            resources.getQuantityString(R.plurals.import_result_cut, cut, cut).takeIf { cut > 0 },
            resources.getQuantityString(R.plurals.import_result_failed, failed, failed).takeIf { failed > 0 },
        ).joinToString(" ")
        manager.notify(RESULT_ID, base(R.string.import_finished).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).build())
    }

    private fun base(title: Int) = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(UiR.drawable.ic_import)
        .setContentTitle(context.getString(title))
        .setContentIntent(context.openAppIntent())

    companion object {
        const val ID = 20
        private const val RESULT_ID = 21
        private const val CHANNEL = "import"
    }
}
