package app.malgyeol.core.audio.capture

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.device.Microphone
import app.malgyeol.core.audio.device.MicrophoneCatalog
import app.malgyeol.core.audio.device.MicrophoneKind
import app.malgyeol.core.audio.settings.VoiceProcessing
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** 실제로 적용된 녹음 조건. 나중에 정확도를 견줄 때 근거가 되도록 녹음과 함께 DB 에 남긴다. */
data class CaptureProfile(val audioSource: String, val activeEffects: List<String>) {
    override fun toString() = "$audioSource;effects=${activeEffects.joinToString("+").ifEmpty { "none" }}"
}

/** 마이크를 여는 자리. 녹음 하나가 도는 동안 마이크를 바꾸거나 다시 열 때도 이것을 거친다. */
@Singleton
class AudioRecordSourceFactory @Inject constructor(
    @ApplicationContext context: Context,
    private val catalog: MicrophoneCatalog,
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)

    /** 48kHz 를 먼저 쓰고, 마이크가 받지 못하면 그 마이크가 내는 가장 높은 표본율을 쓴다. */
    fun chooseFormat(microphone: Microphone?): PcmFormat {
        val supported = microphone?.let(catalog::device)?.sampleRates ?: IntArray(0)
        val candidates = listOf(chooseSampleRate(supported)) + FALLBACK_RATES
        val rate = candidates.first { AudioRecord.getMinBufferSize(it, CHANNEL_MASK, ENCODING) > 0 }
        return PcmFormat(rate)
    }

    /**
     * @param onSilenced 통화 등으로 시스템이 이 입력을 무음으로 바꾸거나 되돌릴 때 불린다.
     */
    @SuppressLint("MissingPermission") // 권한은 녹음 화면이 받는다. 없으면 build() 가 던지고 아래에서 바꿔 던진다.
    @Throws(PcmSourceException::class)
    fun open(
        format: PcmFormat,
        processing: VoiceProcessing,
        microphone: Microphone?,
        onSilenced: (Boolean) -> Unit,
    ): AudioRecordSource {
        // VOICE_RECOGNITION 은 CDD 가 소음 제거와 자동 음량을 끄도록 정한 입력이다.
        val audioSource =
            if (processing.isAnyOn) MediaRecorder.AudioSource.MIC else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val record = try {
            AudioRecord.Builder()
                .setAudioSource(audioSource)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(ENCODING)
                        .setSampleRate(format.sampleRateHz)
                        .setChannelMask(CHANNEL_MASK)
                        .build(),
                )
                .setBufferSizeInBytes(format.bytesPerSecond * DEVICE_BUFFER_SECONDS)
                // 화면이 꺼진 사이 다른 앱이 마이크를 열어도 녹음이 무음으로 바뀌지 않게 한다.
                .setPrivacySensitive(true)
                .build()
        } catch (e: UnsupportedOperationException) {
            throw PcmSourceException("마이크를 열 수 없다", e)
        } catch (e: SecurityException) {
            throw PcmSourceException("마이크 권한이 없다", e)
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw PcmSourceException("마이크를 열 수 없다")
        }
        val source = AudioRecordSource(record, format, audioSource, processing, audioManager, catalog, onSilenced)
        source.select(microphone)
        return source
    }

    private companion object {
        val FALLBACK_RATES = listOf(48_000, 44_100, 16_000)
        const val DEVICE_BUFFER_SECONDS = 4
        const val CHANNEL_MASK = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
    }
}

/** 빈 목록은 「아무 표본율이나 받는다」는 뜻이다(AudioDeviceInfo 문서). */
internal fun chooseSampleRate(supported: IntArray): Int = when {
    supported.isEmpty() || PREFERRED_RATE in supported -> PREFERRED_RATE
    else -> supported.filter { it <= PREFERRED_RATE }.maxOrNull() ?: supported.min()
}

private const val PREFERRED_RATE = 48_000

class AudioRecordSource internal constructor(
    private val record: AudioRecord,
    override val format: PcmFormat,
    audioSource: Int,
    processing: VoiceProcessing,
    private val audioManager: AudioManager,
    private val catalog: MicrophoneCatalog,
    private val onSilenced: (Boolean) -> Unit,
) : PcmSource {
    private val effects: Map<String, AudioEffect>
    val profile: CaptureProfile
    private var usesCommunicationDevice = false
    private var isClosed = false

    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            configs.firstOrNull { it.clientAudioSessionId == record.audioSessionId }
                ?.let { onSilenced(it.isClientSilenced) }
        }
    }

    init {
        val session = record.audioSessionId
        // 끄는 것도 분명히 적용한다. 제조사가 기본으로 켜 두었을 수 있다.
        effects = buildMap {
            if (NoiseSuppressor.isAvailable()) {
                put("ns", apply(NoiseSuppressor.create(session), processing.noiseSuppression))
            }
            if (AutomaticGainControl.isAvailable()) {
                put("agc", apply(AutomaticGainControl.create(session), processing.automaticGain))
            }
            if (AcousticEchoCanceler.isAvailable()) {
                put("aec", apply(AcousticEchoCanceler.create(session), processing.echoCancellation))
            }
        }.filterValues { it != null }.mapValues { it.value!! }
        profile = CaptureProfile(
            audioSource = if (audioSource == MediaRecorder.AudioSource.MIC) "MIC" else "VOICE_RECOGNITION",
            activeEffects = effects.filterValues { it.enabled }.keys.toList(),
        )
        record.registerAudioRecordingCallback(Runnable::run, recordingCallback)
    }

    private fun apply(effect: AudioEffect?, enabled: Boolean): AudioEffect? = effect?.also { it.enabled = enabled }

    /** 녹음 중에도 바꿀 수 있다. 파일의 표본율은 그대로이고 시스템이 맞춰 준다. 이미 닫혔으면 아무 일도 없다. */
    @Synchronized
    fun select(microphone: Microphone?) {
        if (isClosed) return
        val device = microphone?.let(catalog::device)
        routeBluetooth(microphone?.takeIf { it.kind == MicrophoneKind.BLUETOOTH })
        record.preferredDevice = device
    }

    /** Bluetooth 마이크는 통화용 연결을 열어 주어야 소리가 온다. */
    private fun routeBluetooth(microphone: Microphone?) {
        val target = microphone?.let {
            audioManager.availableCommunicationDevices.firstOrNull { device ->
                device.type in BLUETOOTH_TYPES && device.productName?.toString() == it.name
            }
        }
        if (target != null) {
            usesCommunicationDevice = audioManager.setCommunicationDevice(target)
        } else if (usesCommunicationDevice) {
            audioManager.clearCommunicationDevice()
            usesCommunicationDevice = false
        }
    }

    override fun prepareReadThread() = Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)

    override fun start() {
        try {
            record.startRecording()
        } catch (e: IllegalStateException) {
            throw PcmSourceException("녹음을 시작할 수 없다", e)
        }
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw PcmSourceException("녹음을 시작할 수 없다")
    }

    override fun read(buffer: ByteArray): Int {
        val count = record.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
        if (count <= 0) throw PcmSourceException("마이크 읽기 실패: $count")
        return count
    }

    override fun stop() {
        try {
            record.stop()
        } catch (_: IllegalStateException) {
            // 이미 멈춘 상태다.
        }
    }

    @Synchronized
    override fun close() {
        if (isClosed) return
        isClosed = true
        stop()
        record.unregisterAudioRecordingCallback(recordingCallback)
        routeBluetooth(null)
        effects.values.forEach(AudioEffect::release)
        record.release()
    }

    private companion object {
        val BLUETOOTH_TYPES = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
    }
}
