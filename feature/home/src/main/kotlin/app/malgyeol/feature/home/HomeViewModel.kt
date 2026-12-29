package app.malgyeol.feature.home

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.RecordingEditor
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingQuery
import app.malgyeol.core.database.model.RecordingSort
import app.malgyeol.core.importer.Importer
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.VerifiedModels
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private val Context.homeStore: DataStore<Preferences> by preferencesDataStore("home")
private val OLDEST_FIRST = booleanPreferencesKey("oldest_first")

sealed interface HomeFilter {
    data object All : HomeFilter
    data object Favorites : HomeFilter
    data class InFolder(val id: Long) : HomeFilter
}

data class HomeUiState(
    /** 아직 읽지 못했으면 null. 「녹음이 없다」와 구별한다. */
    val recordings: List<Recording>? = null,
    val folders: List<Folder> = emptyList(),
    val filter: HomeFilter = HomeFilter.All,
    val sort: RecordingSort = RecordingSort.NEWEST,
    val searchText: String = "",
    /** 전사를 청한 적이 있는 녹음만 들어 있다. */
    val processing: Map<String, ProcessingStatus> = emptyMap(),
    val hasModel: Boolean = true,
) {
    val isNarrowed: Boolean get() = filter != HomeFilter.All || searchText.isNotBlank()

    /** 처음 연 것처럼 아무것도 없다. 고르거나 줄 세울 것이 없으니 그런 단추도 보이지 않는다. */
    val isUntouched: Boolean get() = recordings?.isEmpty() == true && !isNarrowed && folders.isEmpty()
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val savedState: SavedStateHandle,
    private val repository: RecordingRepository,
    val editor: RecordingEditor,
    val recorder: Recorder,
    val importer: Importer,
    processing: ProcessingRepository,
    models: VerifiedModels,
) : ViewModel() {
    private val searchText = savedState.getStateFlow(KEY_SEARCH, "")
    private val favoritesOnly = savedState.getStateFlow(KEY_FAVORITES, false)
    private val folderId = savedState.getStateFlow<Long?>(KEY_FOLDER, null)
    private val sort: Flow<RecordingSort> = context.homeStore.data
        .map { if (it[OLDEST_FIRST] == true) RecordingSort.OLDEST else RecordingSort.NEWEST }

    private val query = combine(searchText, folderId, favoritesOnly, sort, ::RecordingQuery)

    val state: StateFlow<HomeUiState> = combine(
        query,
        query.flatMapLatest(repository::observe),
        repository.observeFolders(),
        processing.observeStatuses(),
        models.observe(ModelRole.TRANSCRIPTION),
    ) { query, recordings, folders, statuses, model ->
        HomeUiState(
            recordings, folders, query.toFilter(), query.sort, query.titleContains, statuses, hasModel = model != null,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    fun search(text: String) {
        savedState[KEY_SEARCH] = text
    }

    fun show(filter: HomeFilter) {
        savedState[KEY_FAVORITES] = filter == HomeFilter.Favorites
        savedState[KEY_FOLDER] = (filter as? HomeFilter.InFolder)?.id
    }

    fun sortBy(sort: RecordingSort) {
        viewModelScope.launch { context.homeStore.edit { it[OLDEST_FIRST] = sort == RecordingSort.OLDEST } }
    }

    fun createFolder(name: String) {
        viewModelScope.launch { repository.createFolder(name, System.currentTimeMillis()) }
    }

    /** @param onDone 같은 이름이 이미 있으면 false 로 불린다. */
    fun renameFolder(id: Long, name: String, onDone: (Boolean) -> Unit) {
        viewModelScope.launch { onDone(repository.renameFolder(id, name)) }
    }

    fun deleteFolder(id: Long) {
        if (folderId.value == id) show(HomeFilter.All)
        viewModelScope.launch { repository.deleteFolder(id) }
    }

    private fun RecordingQuery.toFilter(): HomeFilter {
        val folder = folderId
        return when {
            favoritesOnly -> HomeFilter.Favorites
            folder != null -> HomeFilter.InFolder(folder)
            else -> HomeFilter.All
        }
    }

    private companion object {
        const val KEY_SEARCH = "search"
        const val KEY_FAVORITES = "favorites"
        const val KEY_FOLDER = "folder"
    }
}
