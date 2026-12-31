package app.malgyeol.feature.settings.lock

import android.app.KeyguardManager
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

/**
 * 본인인지 물은 답.
 *
 * @property unlocks 이 답이면 잠긴 앱을 연다. 물어보지 못한 것은 본인이라는 뜻이 아니라 열지 않는다
 */
internal enum class OwnerAnswer(val unlocks: Boolean) {
    CONFIRMED(unlocks = true),

    /** 물었는데 그만두었다. */
    CLOSED(unlocks = false),

    /** 시스템의 확인 창이 물어보지 못했다. 본인이 아니라는 뜻도, 휴대폰에 잠금이 없다는 뜻도 아니다. */
    UNAVAILABLE(unlocks = false),

    /** 휴대폰에 화면 잠금이 없어 물을 것이 없다. 잠금을 켠 뒤에 없앤 것이고, 없애는 데 이미 본인 확인을 거쳤다. */
    NO_SCREEN_LOCK(unlocks = true),
}

/**
 * 휴대폰이 PIN, 패턴, 비밀번호 가운데 아무것도 없다고 답했는지. 지문은 이것이 있어야 등록할 수 있다.
 *
 * 지문은 묻지 않는다. 지문 장치에 문제가 있을 때의 답과 섞인다. [KeyguardManager.isDeviceSecure] 로도 보지 않는다.
 * 잠금을 맡은 서비스에 닿지 못해도 「없다」고 답한다.
 */
internal fun Context.hasNoScreenLock(): Boolean =
    getSystemService(BiometricManager::class.java).canAuthenticate(DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED

/**
 * 확인 창이 낸 오류([BiometricPrompt] 의 번호)의 뜻. 사람이 그만둔 것으로 아는 번호 말고는 모두 물어보지 못한 것이다.
 * 모르는 번호를 그만둔 것으로 치면 다른 길을 열지 않아 주인이 갇힌다.
 */
internal fun answerFor(error: Int): OwnerAnswer = when (error) {
    BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_TIMEOUT -> OwnerAnswer.CLOSED
    else -> OwnerAnswer.UNAVAILABLE
}

/** 시스템 창으로 본인인지 묻는다. */
internal suspend fun Context.askOwner(title: String): OwnerAnswer {
    if (hasNoScreenLock()) return OwnerAnswer.NO_SCREEN_LOCK
    return suspendCancellableCoroutine { waiting ->
        val signal = CancellationSignal()
        waiting.invokeOnCancellation { signal.cancel() }
        BiometricPrompt.Builder(this).setTitle(title).setAllowedAuthenticators(ALLOWED).setConfirmationRequired(false).build()
            .authenticate(
                signal, mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (waiting.isActive) waiting.resume(OwnerAnswer.CONFIRMED)
                    }

                    override fun onAuthenticationError(code: Int, message: CharSequence) {
                        if (waiting.isActive) waiting.resume(answerFor(code))
                    }
                },
            )
    }
}
