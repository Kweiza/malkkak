package app.malgyeol.core.audio.device

import android.media.AudioDeviceInfo

enum class MicrophoneKind { BUILT_IN, WIRED, USB, BLUETOOTH }

/** 고를 수 있는 마이크 하나. [name] 은 외부 기기일 때 기기가 알려 준 이름이다. */
data class Microphone(val deviceId: Int, val kind: MicrophoneKind, val name: String?)

/** 다음 녹음에서도 같은 마이크를 찾으려고 남기는 값. 기기 번호는 다시 꽂으면 바뀌므로 쓰지 않는다. */
data class MicrophoneChoice(val kind: MicrophoneKind, val name: String?) {
    companion object {
        val BUILT_IN = MicrophoneChoice(MicrophoneKind.BUILT_IN, null)
    }
}

val Microphone.choice: MicrophoneChoice get() = MicrophoneChoice(kind, name)

/** 고른 마이크가 지금 없으면 내장 마이크를 쓴다. 이름만 다르면 같은 종류를 쓴다. */
fun List<Microphone>.resolve(choice: MicrophoneChoice): Microphone? =
    firstOrNull { it.choice == choice }
        ?: firstOrNull { it.kind == choice.kind }
        ?: firstOrNull { it.kind == MicrophoneKind.BUILT_IN }

/** 녹음에 쓸 수 있는 입력만 남긴다. 통화 회선, 화면 녹음용 가상 입력 등은 null. */
internal fun microphoneKind(deviceType: Int): MicrophoneKind? = when (deviceType) {
    AudioDeviceInfo.TYPE_BUILTIN_MIC -> MicrophoneKind.BUILT_IN
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG -> MicrophoneKind.WIRED
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> MicrophoneKind.USB
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> MicrophoneKind.BLUETOOTH
    else -> null
}
