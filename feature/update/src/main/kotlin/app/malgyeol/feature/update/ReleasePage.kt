package app.malgyeol.feature.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import app.malgyeol.core.ui.NoticeDialog

/** 새 버전을 받는 곳. 서버의 답에 든 주소는 쓰지 않고 늘 이것을 연다. */
private const val RELEASE_PAGE = "https://github.com/Kweiza/malkkak/releases/latest"

/** 받는 곳을 브라우저로 여는 일. 열 앱이 없으면 주소를 알려 준다. */
@Composable
internal fun rememberReleasePage(): () -> Unit {
    val context = LocalContext.current
    var hasNoBrowser by rememberSaveable { mutableStateOf(false) }
    if (hasNoBrowser) {
        NoticeDialog(
            stringResource(R.string.update_no_browser_title), stringResource(R.string.update_no_browser_body, RELEASE_PAGE),
            onClose = { hasNoBrowser = false },
        )
    }
    return { hasNoBrowser = !context.openReleasePage() }
}

private fun Context.openReleasePage(): Boolean = try {
    val page = Intent(Intent.ACTION_VIEW, RELEASE_PAGE.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    // 브라우저가 말깍 위에 쌓이지 않게 한다. 말깍을 다시 열면 말깍이 보인다.
    startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: ActivityNotFoundException) {
    false
}
