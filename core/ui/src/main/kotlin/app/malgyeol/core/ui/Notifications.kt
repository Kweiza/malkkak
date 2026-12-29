package app.malgyeol.core.ui

import android.Manifest
import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager

/** 알림을 누르면 앱을 연다. 어느 화면인지는 밖에서 정할 수 없다. */
fun Context.openAppIntent(): PendingIntent = PendingIntent.getActivity(
    this, 0, checkNotNull(packageManager.getLaunchIntentForPackage(packageName)), PendingIntent.FLAG_IMMUTABLE,
)

/** 포그라운드 서비스에 붙지 않은 알림은 허락을 받아야 보인다. */
fun Context.canNotify(): Boolean =
    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/** 앱의 화면이 지금 앞에 있는가. 포그라운드 서비스만 도는 것은 아니다. 보고 있으면 화면이 알려 주므로 끝났다는 알림을 내지 않는다. */
fun isAppVisible(): Boolean =
    RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance <= RunningAppProcessInfo.IMPORTANCE_FOREGROUND
