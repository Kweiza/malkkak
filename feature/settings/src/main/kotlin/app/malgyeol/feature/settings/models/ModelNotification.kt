package app.malgyeol.feature.settings.models

import android.Manifest
import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import app.malgyeol.core.modelmanager.InstallActivity
import app.malgyeol.core.modelmanager.InstallResult
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.feature.settings.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import app.malgyeol.core.ui.R as UiR

/** 모델을 받는 동안과 끝났을 때의 알림. */
@Singleton
class ModelNotification @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.models_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
    }

    fun progressId(id: ModelId): Int = PROGRESS_BASE + id.ordinal

    fun progress(id: ModelId, activity: InstallActivity?): Notification {
        val pause = PendingIntent.getBroadcast(
            context, 0, Intent(context, ModelPauseReceiver::class.java).setAction(id.key), PendingIntent.FLAG_IMMUTABLE,
        )
        return base(id, UiR.drawable.ic_download)
            .setContentText(activity?.let { context.resources.activityText(it) })
            .setProgress(PROGRESS_STEPS, activity?.progressIn(PROGRESS_STEPS) ?: 0, activity == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(UiR.drawable.ic_pause, context.getString(R.string.models_pause), pause)
            .build()
    }

    /** 앱을 보고 있으면 화면이 이미 알려 준다. */
    fun showResult(id: ModelId, result: InstallResult) {
        val isAllowed = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!isAllowed || isAppVisible()) return
        val problem = (result as? InstallResult.Failed)?.problem
        val text = problem?.let { context.resources.problemText(it) } ?: context.getString(R.string.models_notify_installed)
        manager.notify(
            RESULT_BASE + id.ordinal,
            base(id, if (problem == null) UiR.drawable.ic_check else UiR.drawable.ic_warning)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build(),
        )
    }

    private fun base(id: ModelId, icon: Int) = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(icon)
        .setContentTitle(context.getString(id.title))
        .setContentIntent(
            PendingIntent.getActivity(
                context, 0,
                checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        )

    private fun isAppVisible(): Boolean = RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        .importance <= RunningAppProcessInfo.IMPORTANCE_FOREGROUND

    private companion object {
        const val CHANNEL = "models"
        const val PROGRESS_BASE = 100
        const val RESULT_BASE = 200
        const val PROGRESS_STEPS = 1000
    }
}
