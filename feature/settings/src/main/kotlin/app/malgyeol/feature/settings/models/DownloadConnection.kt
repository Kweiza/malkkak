package app.malgyeol.feature.settings.models

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED
import android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN
import android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED
import android.net.NetworkCapabilities.TRANSPORT_ETHERNET
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import android.net.NetworkRequest
import app.malgyeol.feature.settings.AppEdition
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf

/** 휴대폰이 지금 쓰는 연결. */
enum class Reach {
    NONE,
    MOBILE,

    /** 다른 휴대폰의 핫스팟처럼 데이터 요금이 붙는 Wi-Fi. */
    METERED_WIFI,
    WIFI,
}

/**
 * 「Wi-Fi로 받기」가 쓰는 연결. 받는 작업의 조건과 화면의 말이 이것 하나를 본다.
 *
 * 요금이 붙지 않는 모바일 데이터도 있어 「요금이 붙지 않는다」만으로는 모자란다. 유선은 Wi-Fi 와 같이 친다.
 */
internal val WIFI_NETWORK: NetworkRequest = NetworkRequest.Builder()
    .addTransportType(TRANSPORT_WIFI)
    .addTransportType(TRANSPORT_ETHERNET)
    .addCapability(NET_CAPABILITY_INTERNET)
    .addCapability(NET_CAPABILITY_VALIDATED)
    .addCapability(NET_CAPABILITY_NOT_METERED)
    .removeCapability(NET_CAPABILITY_NOT_VPN)
    .build()

internal fun NetworkCapabilities.reach(): Reach = when {
    !hasCapability(NET_CAPABILITY_INTERNET) || !hasCapability(NET_CAPABILITY_VALIDATED) -> Reach.NONE
    WIFI_NETWORK.canBeSatisfiedBy(this) -> Reach.WIFI
    hasTransport(TRANSPORT_WIFI) -> Reach.METERED_WIFI
    else -> Reach.MOBILE
}

/** 어떤 연결인지만 본다. 연결의 이름이나 자리는 읽지 않는다. */
fun interface DownloadConnection {
    fun observe(): Flow<Reach>
}

internal class DeviceConnection @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val edition: AppEdition,
) : DownloadConnection {
    // 연결 상태를 읽는 권한은 online 판의 manifest 에만 있다.
    @SuppressLint("MissingPermission")
    override fun observe(): Flow<Reach> {
        if (!edition.canUseNetwork) return flowOf(Reach.NONE)
        return callbackFlow {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    trySend(capabilities.reach())
                }

                override fun onLost(network: Network) {
                    trySend(Reach.NONE)
                }
            }
            val manager = context.getSystemService(ConnectivityManager::class.java)
            // 연결이 하나도 없으면 아무것도 불리지 않는다.
            if (manager.activeNetwork == null) trySend(Reach.NONE)
            manager.registerDefaultNetworkCallback(callback)
            awaitClose { manager.unregisterNetworkCallback(callback) }
        }.distinctUntilChanged()
    }
}
