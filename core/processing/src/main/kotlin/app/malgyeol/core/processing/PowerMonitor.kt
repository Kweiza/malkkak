package app.malgyeol.core.processing

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/** @property percent 기기가 알려 주지 않으면 null. */
data class Power(val isPlugged: Boolean, val percent: Int?) {
    fun isBelow(limit: Int): Boolean = !isPlugged && percent != null && percent <= limit
}

interface PowerMonitor {
    /** 모으기 시작하면 지금 값부터 나온다. */
    val power: Flow<Power>
}

internal class BatteryPowerMonitor @Inject constructor(@param:ApplicationContext private val context: Context) : PowerMonitor {
    override val power: Flow<Power> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(intent.toPower())
            }
        }
        // 붙여 두는(sticky) 방송이라 등록하자마자 지금 값이 온다. 시스템만 보낼 수 있다.
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        awaitClose { context.unregisterReceiver(receiver) }
    }.conflate().distinctUntilChanged()
}

private fun Intent.toPower(): Power {
    val level = getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = getIntExtra(BatteryManager.EXTRA_SCALE, 0)
    return Power(
        isPlugged = getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
        percent = if (level >= 0 && scale > 0) level * 100 / scale else null,
    )
}
