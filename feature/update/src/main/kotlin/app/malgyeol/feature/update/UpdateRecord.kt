package app.malgyeol.feature.update

import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/**
 * 새 버전 확인에 대해 남겨 둔 것.
 *
 * @property isOn 저절로 확인하고 홈에 알릴지
 * @property askedAt 마지막으로 물은 때(벽시계)
 * @property failures 마지막 답 뒤로 잇달아 답을 듣지 못한 수
 * @property latest 서버가 마지막으로 알려 준 가장 새 버전
 * @property dismissed 사용자가 알림을 닫은 버전
 */
internal data class UpdateRecord(
    val isOn: Boolean = true,
    val askedAt: Long? = null,
    val failures: Int = 0,
    val latest: AppVersion? = null,
    val dismissed: AppVersion? = null,
) {
    /** 하루에 한 번 묻는다. 답을 듣지 못했으면 한 시간 뒤에, 거듭 못 들으면 곱절씩 늦춰 하루까지 물러선다. */
    fun isDue(now: Long): Boolean {
        val passed = now - (askedAt ?: return true)
        val wait = if (failures == 0) 1.days else minOf(1.hours * (1 shl (failures - 1).coerceAtMost(MAX_DOUBLINGS)), 1.days)
        // 시계를 뒤로 돌렸으면 언제 물었는지 모르는 것과 같다.
        return passed < 0 || passed >= wait.inWholeMilliseconds
    }

    /** 깔린 것보다 새 버전. 새로 깔고 나면 저절로 null 이 된다. */
    fun newerThan(installed: AppVersion?): AppVersion? = latest?.takeIf { installed != null && it > installed }

    /** 홈에 알릴 버전. 닫은 것보다 더 새것이 나오면 다시 알린다. */
    fun toAnnounce(installed: AppVersion?): AppVersion? =
        newerThan(installed)?.takeIf { isOn && (dismissed == null || it > dismissed) }

    private companion object {
        const val MAX_DOUBLINGS = 5
    }
}
