package app.malgyeol.feature.settings.models

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.common.EngineSupport
import app.malgyeol.core.modelmanager.ModelManager
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.feature.settings.AppEdition
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class ModelsViewModel @Inject constructor(
    private val manager: ModelManager,
    connection: DownloadConnection,
    edition: AppEdition,
    engines: EngineSupport,
) : ViewModel() {
    val canDownload: Boolean = edition.canUseNetwork

    /** 거짓이면 전에 설치한 것을 지우는 일만 남는다. */
    val canTranscribe: Boolean = engines.canTranscribe()
    val models: StateFlow<List<ModelStatus>?> = manager.statuses

    /** 읽기 전이면 null. */
    val reach: StateFlow<Reach?> = connection.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val freeBytes: StateFlow<Long?> = manager.observeSteps()
        .map { manager.availableSpace() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val unknown = MutableStateFlow<List<String>>(emptyList())

    /** 방금 고른 것 가운데 어느 모델도 아닌 파일의 이름. */
    val unknownFiles: StateFlow<List<String>> = unknown.asStateFlow()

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
