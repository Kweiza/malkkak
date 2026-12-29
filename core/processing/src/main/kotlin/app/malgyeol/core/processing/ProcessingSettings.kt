package app.malgyeol.core.processing

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.malgyeol.core.inference.ComputeDevice
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 전사를 돌릴 장치의 기본값. 근거는 docs/ACCURACY_REPORT.md 의 「S24 Ultra 실측」. */
val DEFAULT_TRANSCRIPTION_DEVICE = ComputeDevice.CPU

/** 엔진이 아는 전사 장치. 화자 분리 엔진은 CPU 만 쓴다. */
val TRANSCRIPTION_DEVICES = listOf(ComputeDevice.CPU, ComputeDevice.GPU)

/**
 * 그 가운데 지금 고를 수 있는 것.
 *
 * GPU 에서 쓸 모델이 없다. F16 은 메모리 때문에 이 폰에서 버티지 못했고, Q8_0 은 CPU 보다 느려 엔진이 막아 두었다.
 * GPU 에서 쓸 모델이 생기면 여기에 더한다.
 */
val USABLE_TRANSCRIPTION_DEVICES = setOf(ComputeDevice.CPU)

private val Context.processingStore: DataStore<Preferences> by preferencesDataStore("processing")

@Singleton
class ProcessingSettings internal constructor(
    private val store: DataStore<Preferences>,
    private val usable: Set<ComputeDevice> = USABLE_TRANSCRIPTION_DEVICES,
) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.processingStore)

    /** 새로 시작하는 전사부터 쓴다. 고른 적이 없거나 고른 것을 이제 쓸 수 없으면 기본값이다. */
    val transcriptionDevice: Flow<ComputeDevice> = store.data.map { saved ->
        usable.firstOrNull { it.name == saved[DEVICE] } ?: DEFAULT_TRANSCRIPTION_DEVICE
    }

    suspend fun setTranscriptionDevice(device: ComputeDevice) {
        store.edit { it[DEVICE] = device.name }
    }

    private companion object {
        val DEVICE = stringPreferencesKey("transcription_device")
    }
}
