package app.malgyeol.core.audio.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.malgyeol.core.audio.device.MicrophoneChoice
import app.malgyeol.core.audio.device.MicrophoneKind
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 기기가 제공하는 소리 처리. 멀리 있는 작은 목소리를 지울 수 있어 모두 꺼 둔 것이 기본이다. */
data class VoiceProcessing(
    val noiseSuppression: Boolean = false,
    val automaticGain: Boolean = false,
    val echoCancellation: Boolean = false,
) {
    val isAnyOn: Boolean get() = noiseSuppression || automaticGain || echoCancellation
}

data class CapturePreferences(
    val processing: VoiceProcessing = VoiceProcessing(),
    val microphone: MicrophoneChoice = MicrophoneChoice.BUILT_IN,
)

private val Context.captureStore: DataStore<Preferences> by preferencesDataStore("capture")

@Singleton
class CaptureSettings internal constructor(private val store: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.captureStore)

    val preferences: Flow<CapturePreferences> = store.data.map { it.toCapturePreferences() }

    suspend fun setProcessing(processing: VoiceProcessing) {
        store.edit {
            it[NOISE_SUPPRESSION] = processing.noiseSuppression
            it[AUTOMATIC_GAIN] = processing.automaticGain
            it[ECHO_CANCELLATION] = processing.echoCancellation
        }
    }

    suspend fun setMicrophone(choice: MicrophoneChoice) {
        store.edit {
            it[MICROPHONE_KIND] = choice.kind.name
            if (choice.name == null) it.remove(MICROPHONE_NAME) else it[MICROPHONE_NAME] = choice.name
        }
    }

    private fun Preferences.toCapturePreferences() = CapturePreferences(
        processing = VoiceProcessing(
            noiseSuppression = this[NOISE_SUPPRESSION] ?: false,
            automaticGain = this[AUTOMATIC_GAIN] ?: false,
            echoCancellation = this[ECHO_CANCELLATION] ?: false,
        ),
        microphone = MicrophoneKind.entries.firstOrNull { it.name == this[MICROPHONE_KIND] }
            ?.let { MicrophoneChoice(it, this[MICROPHONE_NAME]) }
            ?: MicrophoneChoice.BUILT_IN,
    )

    private companion object {
        val NOISE_SUPPRESSION = booleanPreferencesKey("noise_suppression")
        val AUTOMATIC_GAIN = booleanPreferencesKey("automatic_gain")
        val ECHO_CANCELLATION = booleanPreferencesKey("echo_cancellation")
        val MICROPHONE_KIND = stringPreferencesKey("microphone_kind")
        val MICROPHONE_NAME = stringPreferencesKey("microphone_name")
    }
}
