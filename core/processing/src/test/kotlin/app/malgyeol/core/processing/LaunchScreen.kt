package app.malgyeol.core.processing

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import org.robolectric.Shadows.shadowOf

/** 알림을 누르면 열 앱의 첫 화면을 둔다. 이 모듈에는 화면이 없어, 없으면 알림을 만들지 못한다. */
internal fun Application.addLaunchScreen() {
    val screen = ComponentName(this, "Main")
    shadowOf(packageManager).run {
        addActivityIfNotPresent(screen)
        addIntentFilterForActivity(screen, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
    }
}
