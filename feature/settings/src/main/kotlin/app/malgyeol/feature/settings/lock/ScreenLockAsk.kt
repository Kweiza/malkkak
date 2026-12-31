package app.malgyeol.feature.settings.lock

import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import app.malgyeol.core.common.withoutMessage

/**
 * 휴대폰의 PIN, 패턴, 비밀번호를 묻는 설정 앱의 화면을 여는 일. 확인 창([askOwner])이 답하지 못할 때([OwnerAnswer.UNAVAILABLE])만 쓴다.
 *
 * 그 화면은 지문 장치가 고장 났으면 PIN, 패턴, 비밀번호를 묻는다. 이것마저 안 되면 휴대폰의 화면 잠금을 없애고 연다([OwnerAnswer.NO_SCREEN_LOCK]).
 * 그래서 주인이 영영 갇히지는 않는다.
 *
 * @param onConfirmed 맞게 넣었다. 그 화면을 보는 사이에 화면을 돌려도 불린다.
 */
@Composable
internal fun rememberScreenLockAsk(title: String, onConfirmed: () -> Unit): () -> Unit {
    val keyguard = LocalContext.current.getSystemService(KeyguardManager::class.java)
    val screen = rememberLauncherForActivityResult(StartActivityForResult()) { if (it.resultCode == Activity.RESULT_OK) onConfirmed() }
    return {
        try {
            @Suppress("DEPRECATION") // 새 확인 창이 답하지 못할 때 여는 것이라 그 창으로 대신할 수 없다.
            keyguard.createConfirmDeviceCredentialIntent(title, null)?.let(screen::launch)
        } catch (e: ActivityNotFoundException) {
            Log.w("Lock", "화면 잠금을 묻는 화면이 없다: ${e.withoutMessage()}")
        }
    }
}
