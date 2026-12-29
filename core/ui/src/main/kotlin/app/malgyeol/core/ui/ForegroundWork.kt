package app.malgyeol.core.ui

import android.app.Notification
import android.app.Service
import android.content.pm.ServiceInfo
import android.os.Build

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
     */
    fun start(service: Service, notificationId: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            service.startForeground(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        } else {
            service.startForeground(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
    }

    /** 시스템이 허락하는 시간과 같다. 깨워 두는 자물쇠를 어떤 까닭으로든 놓지 못해도 여기서 풀린다. */
    const val TIME_LIMIT_MILLIS = 6 * 60 * 60_000L
}
