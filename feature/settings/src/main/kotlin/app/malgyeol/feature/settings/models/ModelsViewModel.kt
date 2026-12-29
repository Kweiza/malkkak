package app.malgyeol.feature.settings.models

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.inference.EngineAvailability
import app.malgyeol.core.inference.EngineProvider
import app.malgyeol.core.inference.TranscriptionEngine
import app.malgyeol.core.modelmanager.ModelManager
import app.malgyeol.core.modelmanager.ModelSettings
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.feature.settings.AppEdition
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class ModelsViewModel @Inject constructor(
    private val manager: ModelManager,
    private val settings: ModelSettings,
    edition: AppEdition,
    transcription: EngineProvider<@JvmSuppressWildcards TranscriptionEngine>,
) : ViewModel() {
    val canDownload: Boolean = edition.canUseNetwork
    val models: StateFlow<List<ModelStatus>?> = manager.statuses
    val engine: StateFlow<EngineAvailability> = transcription.availability

    val isWifiOnly: StateFlow<Boolean> = settings.isWifiOnly.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** 설치하거나 지울 때만 달라지므로 진행률마다 다시 재지 않는다. */
    val freeBytes: StateFlow<Long?> = manager.statuses.filterNotNull()
        .distinctUntilChangedBy { all -> all.map { it.installed to it.activity?.javaClass } }
        .map { manager.availableSpace() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val unknown = MutableStateFlow<List<String>>(emptyList())

    /** 방금 고른 것 가운데 어느 모델도 아닌 파일의 이름. */
    val unknownFiles: StateFlow<List<String>> = unknown.asStateFlow()

    fun download(id: ModelId) {
        viewModelScope.launch { manager.download(id, settings.isWifiOnly.first()) }
    }

    fun setWifiOnly(isOn: Boolean) {
        viewModelScope.launch {
            settings.setWifiOnly(isOn)
            manager.useWifiOnly(isOn)
        }
    }

    fun install(uris: List<String>) {
        viewModelScope.launch { unknown.value = manager.installFiles(uris) }
    }

    fun dismissUnknownFiles() {
        unknown.value = emptyList()
    }

    fun pause(id: ModelId) = manager.pause(id)
    fun check(id: ModelId) = manager.verify(id)
    fun discard(id: ModelId) = manager.discardPartial(id)
    fun delete(id: ModelId) = manager.remove(id)
}
