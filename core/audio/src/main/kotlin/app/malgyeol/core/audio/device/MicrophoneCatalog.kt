package app.malgyeol.core.audio.device

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/** 지금 연결된 마이크 목록. */
@Singleton
class MicrophoneCatalog @Inject constructor(@ApplicationContext context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)

    /** 꽂거나 빼면 새 목록이 나온다. */
    val microphones: Flow<List<Microphone>> = callbackFlow {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { trySend(current()) }
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { trySend(current()) }
        }
        audioManager.registerAudioDeviceCallback(callback, null)
        trySend(current())
        awaitClose { audioManager.unregisterAudioDeviceCallback(callback) }
    }.conflate().distinctUntilChanged()

    fun current(): List<Microphone> = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        .mapNotNull { device ->
            val kind = microphoneKind(device.type) ?: return@mapNotNull null
            val name = device.productName?.toString()?.takeIf { kind != MicrophoneKind.BUILT_IN && it.isNotBlank() }
            Microphone(device.id, kind, name)
        }
        // 내장 마이크는 위아래가 따로 잡히지만 쓰는 사람에게는 하나다.
        .distinctBy { it.choice }
        .sortedBy { it.kind }

    internal fun device(microphone: Microphone): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == microphone.deviceId }
}
