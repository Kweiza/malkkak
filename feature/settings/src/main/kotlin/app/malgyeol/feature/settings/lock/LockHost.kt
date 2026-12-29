package app.malgyeol.feature.settings.lock

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import app.malgyeol.feature.settings.R

/**
 * 잠긴 동안 앱의 화면을 아예 그리지 않는다. 가리기만 하면 그 위에 뜨는 대화상자와 화면 읽기 기능으로 내용이 샌다.
 * 보던 자리는 따로 들고 있다가 풀면 되돌린다.
 */
@Composable
fun LockHost(lock: AppLock, content: @Composable () -> Unit) {
    val activity = LocalActivity.current
    val isOn = lock.isOn
    // 최근 앱 목록의 미리 보기는 잠금을 거치지 않는다.
    LaunchedEffect(activity, isOn) { if (isOn != null) activity?.setRecentsScreenshotEnabled(!isOn) }
    val holder = rememberSaveableStateHolder()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (lock.state) {
            LockState.READING -> Unit
            LockState.LOCKED -> LockScreen(onUnlock = lock::unlock)
            LockState.OPEN -> holder.SaveableStateProvider("app", content)
        }
    }
}

@Composable
private fun LockScreen(onUnlock: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val title = stringResource(R.string.lock_ask)
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        lifecycle.withResumed {}
        // 휴대폰의 화면 잠금을 없앴으면 물을 길이 없다. 없애는 데 이미 본인 확인을 거쳤으므로 열어 준다.
        if (!context.canCheckOwner() || context.checkOwner(title)) onUnlock()
    }
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.lock_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Button({ attempt++ }, Modifier.heightIn(min = 52.dp)) { Text(stringResource(R.string.lock_unlock)) }
    }
}
