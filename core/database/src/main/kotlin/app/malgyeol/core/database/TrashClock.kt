package app.malgyeol.core.database

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.DateTimeException
import javax.inject.Inject

/**
 * 한 번에 읽은 휴대폰의 시계들. 사용자가 바꿀 수 있는 벽시계는 일부러 없다.
 *
 * @property boot 휴대폰을 켠 횟수. 같으면 그 사이 다시 켜지 않았다.
 * @property elapsedMillis 켠 뒤로 흐른 시간. 잠든 동안도 세고 뒤로 가지 않는다.
 * @property networkMillis 시스템이 망에서 받아 둔 시각. 켠 뒤로 받은 적이 없으면 null.
 */
data class ClockReading(val boot: Int, val elapsedMillis: Long, val networkMillis: Long?)

/**
 * 휴지통에서 흐른 시간.
 *
 * 벽시계를 뒤로 돌리거나 앞으로 크게 돌려도 달라지지 않는다. 틀릴 수 있을 때는 늘 덜 센다. 늦게 지우는 것은
 * 괜찮지만 일찍 지우면 돌이킬 수 없다.
 *
 * @property reading 여기까지 센 때의 시계.
 */
internal data class TrashTime(val millis: Long, val reading: ClockReading) {
    fun at(now: ClockReading): TrashTime {
        val isSameBoot = now.boot == reading.boot
        // 두 곳에서 한꺼번에 읽으면 먼저 읽은 것이 나중에 올 수 있다.
        if (isSameBoot && now.elapsedMillis <= reading.elapsedMillis) return this
        val passed = when {
            isSameBoot -> now.elapsedMillis - reading.elapsedMillis
            // 껐다 켰다. 꺼지기까지와 꺼져 있던 동안은 망의 시각으로만 알 수 있다. 모르면 켠 뒤로 흐른 만큼만 센다.
            now.networkMillis != null && reading.networkMillis != null ->
                maxOf(now.elapsedMillis, now.networkMillis - reading.networkMillis)
            else -> now.elapsedMillis
        }
        // 껐다 켠 뒤에 아직 망의 시각을 모르면 비워 둔다. 덜 센 것을 옛 시각에 이어 적으면 지금 넣은 녹음에게 꺼져 있던 동안까지
        // 흐른 것이 되어 다음에 일찍 지운다.
        return TrashTime(millis + passed, if (isSameBoot) now.copy(networkMillis = now.networkMillis ?: reading.networkMillis?.plus(passed)) else now)
    }
}

/** 휴대폰의 시계를 읽는다. 시험은 여기를 갈아 끼운다. */
fun interface DeviceClock {
    fun read(): ClockReading
}

internal class AndroidClock @Inject constructor(@param:ApplicationContext private val context: Context) : DeviceClock {
    override fun read() = ClockReading(
        boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0),
        elapsedMillis = SystemClock.elapsedRealtime(),
        // 시스템이 이미 받아 둔 것을 묻기만 한다. 앱이 망에 나가지 않는다.
        networkMillis = try {
            SystemClock.currentNetworkTimeClock().millis()
        } catch (_: DateTimeException) {
            null
        },
    )
}
