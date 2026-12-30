package app.malgyeol.core.ui

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.Service
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import app.malgyeol.core.common.withoutMessage

/**
 * 소리를 풀거나 받아 적는 것처럼 오래 걸리는 일을 하는 서비스가 함께 쓰는 값.
 *
 * 종류는 `mediaProcessing` 이다(소리 파일을 다른 꼴로 바꾸는 오래 걸리는 일). 시스템이 24시간에 6시간까지
 * 허락하고, 다 쓰면 `onTimeout` 을 부른다. 이 종류가 없던 Android 14 에서는 `dataSync` 이고 시간 제한이 없다.
 */
object ForegroundWork {
    /**
     * `startForeground` 를 직접 부른다. ServiceCompat 은 Android 14 에 있던 종류만 넘기고 `mediaProcessing` 은
     * 지워 버려, 시스템이 앱을 죽인다.
     *
     * @return 시스템이 막았으면 false. 하루 몫을 다 쓴 뒤 앱이 뒤에 있을 때다. 서비스는 시스템이 언제든 멈출 수 있는 보통 서비스로 남는다.
     */
    fun start(service: Service, notificationId: Int, notification: Notification): Boolean {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        return try {
            service.startForeground(notificationId, notification, type)
            true
        } catch (e: ForegroundServiceStartNotAllowedException) {
            Log.i("ForegroundWork", "포그라운드에 오르지 못했다: ${e.withoutMessage()}")
            false
        }
    }

    /** 시스템이 허락하는 시간과 같다. 깨워 두는 자물쇠를 어떤 까닭으로든 놓지 못해도 여기서 풀린다. */
    const val TIME_LIMIT_MILLIS = 6 * 60 * 60_000L
}
