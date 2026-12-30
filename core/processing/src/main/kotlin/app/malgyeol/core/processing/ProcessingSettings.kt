package app.malgyeol.core.processing

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.malgyeol.core.common.Edits
import app.malgyeol.core.common.EngineSupport
import app.malgyeol.core.common.SettingsFile
import app.malgyeol.core.common.startOver
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.TranscriptStyle
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * 전사를 돌릴 장치의 기본값. 12분 녹음이 앱에서 CPU 로 9~11분, NPU 로 2분 남짓 걸렸다(docs/PERFORMANCE_REPORT.md 의 「NPU 로 전사」).
 * NPU 에 올릴 모델이 없으면 [Transcriber] 가 CPU 로 한다.
 */
val DEFAULT_TRANSCRIPTION_DEVICE = ComputeDevice.NPU

/** 엔진이 아는 전사 장치. 화자 분리 엔진은 CPU 만 쓴다. */
val TRANSCRIPTION_DEVICES = listOf(ComputeDevice.CPU, ComputeDevice.GPU, ComputeDevice.NPU)

/**
 * 그 가운데 지금 고를 수 있는 것.
 *
 * GPU 에서 쓸 모델이 없다. F16 은 메모리 때문에 이 폰에서 버티지 못했고, Q8_0 은 CPU 보다 느려 엔진이 막아 두었다.
 * GPU 에서 쓸 모델이 생기면 여기에 더한다.
 */
private val USABLE_TRANSCRIPTION_DEVICES = setOf(ComputeDevice.CPU, ComputeDevice.NPU)

/** 고를 수 있는 말. 모델은 14개를 알지만 정확도를 잰 것은 한국어뿐이다. 이름이 그대로 저장된다. */
enum class SpokenLanguage(val code: String?) {
    KOREAN("ko"),
    ENGLISH("en"),
    JAPANESE("ja"),
    CHINESE("zh"),

    /** 모델이 알아낸다. */
    AUTO(null),
}

/**
 * 새로 시작하는 전사에 쓰는 값.
 *
 * @property rehearsMissed 말소리가 있는데 글이 빠진 자리를 다시 듣는다. 폰과 한국어 실제 회의에서 재기 전이라 고르기 전에는 하지 않는다.
 */
data class TranscriptDefaults(
    val language: SpokenLanguage = SpokenLanguage.KOREAN,
    val style: TranscriptStyle = TranscriptStyle.VERBATIM,
    val hasSpeakers: Boolean = true,
    val rehearsMissed: Boolean = false,
) {
    /** 이대로 빠짐없이 하는 데 드는 모델. 쓰는 차례다. */
    val neededModels: List<ModelRole>
        get() = listOfNotNull(ModelRole.TRANSCRIPTION, ModelRole.DIARIZATION.takeIf { hasSpeakers })

    fun toOptions() = TranscriptOptions(language.code, style, hasSpeakers, rehearsMissed = rehearsMissed)
}

private val Context.processingStore: DataStore<Preferences> by preferencesDataStore("processing", startOver())

@Singleton
class ProcessingSettings internal constructor(
    private val file: SettingsFile,
    internal val usable: Set<ComputeDevice> = USABLE_TRANSCRIPTION_DEVICES,
    private val engines: EngineSupport = EngineSupport { true },
) {
    @Inject constructor(@ApplicationContext context: Context, edits: Edits, engines: EngineSupport) :
        this(SettingsFile(context.processingStore, edits), engines = engines)

    /** 새로 시작하는 전사부터 쓴다. 고른 적이 없거나 고른 것을 이제 쓸 수 없으면 기본값이다. */
    val transcriptionDevice: Flow<ComputeDevice> = file.data.map { saved ->
        usable.firstOrNull { it.name == saved[DEVICE] } ?: DEFAULT_TRANSCRIPTION_DEVICE
    }

    /**
     * 전사는 배터리를 많이 쓴다. 그래서 고르기 전에는 저절로 하지 않는다. 녹음만 되는 휴대폰에서는 무엇을 골라 두었든 하지 않는다.
     * 앞선 판에서 켠 것이 남아 있으면, 받을 수 없는 모델을 녹음마다 기다린다.
     */
    val autoTranscription: Flow<AutoTranscription> = file.data.map { saved ->
        if (engines.canTranscribe()) saved.choice(AUTO, AutoTranscription.OFF) else AutoTranscription.OFF
    }

    /** 녹음하는 동안 미리 전사할지. 저절로 전사하기로 한 녹음에만 쓴다. 폰에서 재기 전이라 고르기 전에는 하지 않는다. */
    val startsWhileRecording: Flow<Boolean> = file.data.map { it[WHILE_RECORDING] ?: false }

    val defaults: Flow<TranscriptDefaults> = file.data.map { it.toDefaults() }

    suspend fun setTranscriptionDevice(device: ComputeDevice) {
        file.change { it[DEVICE] = device.name }
    }

    suspend fun setAutoTranscription(choice: AutoTranscription) {
        file.change { it[AUTO] = choice.name }
    }

    suspend fun setStartsWhileRecording(isOn: Boolean) {
        file.change { it[WHILE_RECORDING] = isOn }
    }

    /** 저장된 값에서 바꾼다. 앞서 바꾼 것이 화면에 오기 전에 또 바꿔도 되돌리지 않는다. */
    suspend fun changeDefaults(change: TranscriptDefaults.() -> TranscriptDefaults) {
        file.change {
            val defaults = it.toDefaults().change()
            it[LANGUAGE] = defaults.language.name
            it[STYLE] = defaults.style.name
            it[SPEAKERS] = defaults.hasSpeakers
            it[REHEAR] = defaults.rehearsMissed
        }
    }

    private fun Preferences.toDefaults() = TranscriptDefaults(
        choice(LANGUAGE, SpokenLanguage.KOREAN), choice(STYLE, TranscriptStyle.VERBATIM), this[SPEAKERS] ?: true, this[REHEAR] ?: false,
    )

    private companion object {
        /** 앞서 쓰던 `transcription_device` 는 CPU 하나만 누를 수 있던 때의 것이라 고른 것으로 치지 않는다. */
        val DEVICE = stringPreferencesKey("transcribe_on")
        val AUTO = stringPreferencesKey("auto_transcription")
        val WHILE_RECORDING = booleanPreferencesKey("while_recording")
        val LANGUAGE = stringPreferencesKey("language")
        val STYLE = stringPreferencesKey("style")
        val SPEAKERS = booleanPreferencesKey("has_speakers")
        val REHEAR = booleanPreferencesKey("rehear_missed")
    }
}

/** 저장된 이름이 없거나 이 앱이 모르는 이름이면 [default]. */
private inline fun <reified T : Enum<T>> Preferences.choice(key: Preferences.Key<String>, default: T): T =
    enumValues<T>().firstOrNull { it.name == this[key] } ?: default
