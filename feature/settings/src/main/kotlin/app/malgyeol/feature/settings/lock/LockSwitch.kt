package app.malgyeol.feature.settings.lock

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.core.ui.SwitchRow
import app.malgyeol.feature.settings.R
import kotlinx.coroutines.launch

/** 켤 때도 끌 때도 본인인지 먼저 묻는다. 확인할 수 없는 채로 켜면 다시 열 수 없다. */
@Composable
internal fun LockSwitch(lock: AppLock) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var hasNoScreenLock by rememberSaveable { mutableStateOf(false) }
    // 휴대폰의 화면 잠금을 묻는 화면에 다녀와서 켤지 끌지.
    var wanted by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.lock_change)
    val askScreenLock = rememberScreenLockAsk(title) { scope.launch { lock.setOn(wanted) } }
    SwitchRow(stringResource(R.string.settings_lock_title), stringResource(R.string.settings_lock_body), lock.isOn == true) { isOn ->
        scope.launch {
            when (context.askOwner(title)) {
                OwnerAnswer.CONFIRMED -> lock.setOn(isOn)
                OwnerAnswer.NO_SCREEN_LOCK -> if (isOn) hasNoScreenLock = true else lock.setOn(false)
                OwnerAnswer.UNAVAILABLE -> { wanted = isOn; lifecycle.withResumed(askScreenLock) }
                OwnerAnswer.CLOSED -> Unit
            }
        }
    }
    if (hasNoScreenLock) {
        NoticeDialog(stringResource(R.string.lock_no_screen_lock_title), stringResource(R.string.lock_no_screen_lock_body)) {
            hasNoScreenLock = false
        }
    }
}
