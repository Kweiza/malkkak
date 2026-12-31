package app.malgyeol.core.processing.measure

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject

/** 기기에서 바로 읽는 값. 읽지 못하면 null 이다. */
interface DeviceProbe {
    /** 기기가 자도 가는 시계(ms). */
    fun clockMillis(): Long

    /** `PowerManager.THERMAL_STATUS_*`, 0~6. */
    fun thermalStatus(): Int

    /** 앱 본체가 쥔 물리 메모리. */
    fun appMemoryBytes(): Long?

    /** 엔진 프로세스가 쥔 물리 메모리. 떠 있지 않으면 null. */
    fun engineMemoryBytes(): Long?
}

internal class AndroidDeviceProbe @Inject constructor(@param:ApplicationContext private val context: Context) : DeviceProbe {
    private val power = context.getSystemService(PowerManager::class.java)
    private val activities = context.getSystemService(ActivityManager::class.java)

    override fun clockMillis(): Long = SystemClock.elapsedRealtime()

    override fun thermalStatus(): Int = power.currentThermalStatus

    override fun appMemoryBytes(): Long? = residentBytes(Process.myPid())

    override fun engineMemoryBytes(): Long? =
        activities.runningAppProcesses.orEmpty().firstOrNull { it.processName.endsWith(ENGINE_PROCESS) }?.let { residentBytes(it.pid) }

    /** 같은 앱의 프로세스는 `/proc` 에서 읽을 수 있다. 메모리에 매핑한 모델 파일도 들어간다. */
    private fun residentBytes(pid: Int): Long? = try {
        File("/proc/$pid/status").useLines(block = ::residentBytesIn)
    } catch (_: IOException) {
        null // 그 사이 끝났다.
    }

    private companion object {
        /** core/engine 의 manifest 에 적은 이름. */
        const val ENGINE_PROCESS = ":engine"
    }
}

/** `VmRSS:   123456 kB` */
internal fun residentBytesIn(status: Sequence<String>): Long? =
    status.firstOrNull { it.startsWith("VmRSS:") }?.filter(Char::isDigit)?.toLongOrNull()?.times(1024)
