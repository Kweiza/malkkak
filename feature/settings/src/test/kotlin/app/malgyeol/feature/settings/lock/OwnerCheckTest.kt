package app.malgyeol.feature.settings.lock

import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OwnerCheckTest {
    private val context = RuntimeEnvironment.getApplication()
    private val keyguard = shadowOf(context.getSystemService(KeyguardManager::class.java))
    private val biometrics = Shadow.extract<ShadowBiometricManager>(context.getSystemService(BiometricManager::class.java))

    /** 잠금이 없다고 여기면 앱을 연다. 그래서 휴대폰이 없다고 또렷이 답할 때만 그렇게 안다. */
    @Test
    fun `화면 잠금이 없다는 답과 답하지 못한 것을 가른다`() {
        // 잠금을 맡은 서비스에 닿지 못하면 잠가 둔 휴대폰도 이렇게 답한다.
        keyguard.setIsDeviceSecure(false)
        fun answer(code: Int) = context.also { biometrics.setAuthenticatorType(code) }.hasNoScreenLock()

        assertThat(answer(BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED)).isTrue()
        assertThat(answer(BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE)).isFalse()
        assertThat(answer(BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE)).isFalse()
        assertThat(answer(BiometricManager.Authenticators.DEVICE_CREDENTIAL)).isFalse()
    }

    @Test
    fun `사람이 그만둔 것과 장치가 물어보지 못한 것을 가른다`() {
        val closed = listOf(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_TIMEOUT)
        val unavailable = listOf(
            BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE, BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT,
            BiometricPrompt.BIOMETRIC_ERROR_UNABLE_TO_PROCESS, BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS,
            BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT, BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT,
            BiometricPrompt.BIOMETRIC_ERROR_VENDOR, BiometricPrompt.BIOMETRIC_ERROR_CANCELED,
            BiometricPrompt.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED,
            // 뒤에 나올 Android 가 새로 만들 번호.
            999,
        )
        for (code in closed) assertWithMessage("$code").that(answerFor(code)).isEqualTo(OwnerAnswer.CLOSED)
        for (code in unavailable) assertWithMessage("$code").that(answerFor(code)).isEqualTo(OwnerAnswer.UNAVAILABLE)
    }

    @Test
    fun `본인이 맞거나 휴대폰에 잠금이 없을 때만 잠긴 앱을 연다`() {
        assertThat(OwnerAnswer.entries.filter(OwnerAnswer::unlocks)).containsExactly(OwnerAnswer.CONFIRMED, OwnerAnswer.NO_SCREEN_LOCK)
    }
}
