package app.malgyeol.feature.settings.lock

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** 지문이 없거나 젖어서 안 되면 휴대폰의 PIN, 패턴, 비밀번호로 푼다. */
private const val ALLOWED = BIOMETRIC_STRONG or DEVICE_CREDENTIAL

/** 휴대폰에 화면 잠금이 있어 본인인지 물을 수 있는지. */
internal fun Context.canCheckOwner(): Boolean =
    getSystemService(BiometricManager::class.java).canAuthenticate(ALLOWED) == BiometricManager.BIOMETRIC_SUCCESS

/** 시스템 창으로 본인인지 묻는다. 그만두거나 여러 번 틀리면 거짓. */
internal suspend fun Context.checkOwner(title: String): Boolean = suspendCancellableCoroutine { waiting ->
    val signal = CancellationSignal()
    waiting.invokeOnCancellation { signal.cancel() }
    BiometricPrompt.Builder(this).setTitle(title).setAllowedAuthenticators(ALLOWED).setConfirmationRequired(false).build()
        .authenticate(
            signal, mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (waiting.isActive) waiting.resume(true)
                }

                override fun onAuthenticationError(code: Int, message: CharSequence) {
                    if (waiting.isActive) waiting.resume(false)
                }
            },
        )
}
