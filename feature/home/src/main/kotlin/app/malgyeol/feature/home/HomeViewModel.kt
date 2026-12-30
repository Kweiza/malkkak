package app.malgyeol.feature.home

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.common.EngineSupport
import app.malgyeol.core.common.SettingsFile
import app.malgyeol.core.common.startOver
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.RecordingEditor
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.TranscriptRepository
import app.malgyeol.core.database.Trash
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val Context.homeStore: DataStore<Preferences> by preferencesDataStore("home", startOver())
private val OLDEST_FIRST = booleanPreferencesKey("oldest_first")

sealed interface HomeFilter {
    data object All : HomeFilter
    data object Favorites : HomeFilter
    data class InFolder(val id: Long) : HomeFilter
}

data class HomeUiState(
    /** 아직 읽지 못했으면 null. 「녹음이 없다」와 구별한다. 찾는 중이면 찾은 녹음만 들어 있다. */
    val recordings: List<Recording>? = null,
    /** 찾는 중이 아니면 null. 글자를 막 고쳤으면 앞에 찾은 것이 새것이 나올 때까지 남아 있다. */
    val findings: Findings? = null,
    val folders: List<Folder> = emptyList(),
    val filter: HomeFilter = HomeFilter.All,
    val sort: RecordingSort = RecordingSort.NEWEST,
    /** 전사를 청한 적이 있는 녹음만 들어 있다. */
    val processing: Map<String, ProcessingStatus> = emptyMap(),
    /** 화자를 나눈 녹음만 들어 있다. */
    val speakerCounts: Map<String, Int> = emptyMap(),
    val hasModel: Boolean = true,
) {
    val isNarrowed: Boolean get() = filter != HomeFilter.All || findings != null

    /** 처음 연 것처럼 아무것도 없다. 고르거나 줄 세울 것이 없으니 그런 단추도 보이지 않는다. */
    val isUntouched: Boolean get() = recordings?.isEmpty() == true && !isNarrowed && folders.isEmpty()
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val savedState: SavedStateHandle,
    private val repository: RecordingRepository,
    val editor: RecordingEditor,
    private val edits: EditRunner,
    val recorder: Recorder,
    val importer: Importer,
    trash: Trash,
    processing: ProcessingRepository,
    transcripts: TranscriptRepository,
    models: VerifiedModels,
    engines: EngineSupport,
) : ViewModel() {
    val canTranscribe: Boolean = engines.canTranscribe()

    /** 입력칸은 이것을 바로 읽는다. 찾은 결과와 함께 돌아온 글을 넣으면 빨리 칠 때 글자가 빠진다. */
    val searchText: StateFlow<String> = savedState.getStateFlow(KEY_SEARCH, "")

    /** 찾은 줄을 모두 펼친 녹음. */
    private val expanded = MutableStateFlow(emptySet<String>())
    private val favoritesOnly = savedState.getStateFlow(KEY_FAVORITES, false)
    private val folderId = savedState.getStateFlow<Long?>(KEY_FOLDER, null)
    private val settings = SettingsFile(context.homeStore, edits)
    private val sort: Flow<RecordingSort> = settings.data
        .map { if (it[OLDEST_FIRST] == true) RecordingSort.OLDEST else RecordingSort.NEWEST }

    private val query = combine(folderId, favoritesOnly, sort, ::RecordingQuery)

    /** 글자를 칠 때마다 모든 글을 훑지 않게, 손이 잠깐 멈춘 뒤에 찾는다. */
    private val findings: Flow<Findings?> = searchText
        .debounce { if (it.isBlank()) 0 else TYPING_PAUSE_MILLIS }
        .flatMapLatest { text ->
            if (text.isBlank()) flowOf(null)
            else expanded.flatMapLatest { transcripts.observeFound(text, it) }.map { Findings(text, it) }
        }

    val state: StateFlow<HomeUiState> = combine(
        query,
        combine(query.flatMapLatest(repository::observe), findings) { all, findings ->
            (if (findings == null) all else all.filter(findings::has)) to findings
        },
        repository.observeFolders(),
        combine(processing.observeStatuses(), transcripts.observeSpeakerCounts(), ::Pair),
        models.observe(ModelRole.TRANSCRIPTION),
    ) { query, (recordings, findings), folders, (statuses, speakerCounts), model ->
        HomeUiState(recordings, findings, folders, query.toFilter(), query.sort, statuses, speakerCounts, hasModel = model != null)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    val hasTrash: StateFlow<Boolean> =
        trash.observeCount().map { it > 0 }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    init {
        // 가져온 뒤에 삭제한 것은 가져온 결과에서도 치운다.
        viewModelScope.launch { repository.observeRemoved().collect { it.forEach(importer.queue::cancel) } }
    }

    fun search(text: String) {
        savedState[KEY_SEARCH] = text
        expanded.value = emptySet()
    }

    /** 이 녹음에서 찾은 줄을 모두 보인다. */
    fun expand(recordingId: String) = expanded.update { it + recordingId }

    fun show(filter: HomeFilter) {
        savedState[KEY_FAVORITES] = filter == HomeFilter.Favorites
        savedState[KEY_FOLDER] = (filter as? HomeFilter.InFolder)?.id
    }

    fun sortBy(sort: RecordingSort) {
        viewModelScope.launch { settings.change { it[OLDEST_FIRST] = sort == RecordingSort.OLDEST } }
    }

    /** 적었으면 true. */
    suspend fun createFolder(name: String): Boolean = edits.run { repository.createFolder(name, System.currentTimeMillis()) } != null

    /** 적었으면 true. 다른 폴더가 이미 쓰는 이름이면 [onTaken] 을 부른다. */
    suspend fun renameFolder(id: Long, name: String, onTaken: () -> Unit): Boolean {
        val isRenamed = edits.run { repository.renameFolder(id, name) } ?: return false
        if (!isRenamed) onTaken()
        return isRenamed
    }

    fun deleteFolder(id: Long) {
        if (folderId.value == id) show(HomeFilter.All)
        edits.launch { repository.deleteFolder(id) }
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
        const val TYPING_PAUSE_MILLIS = 150L
        const val KEY_SEARCH = "search"
        const val KEY_FAVORITES = "favorites"
        const val KEY_FOLDER = "folder"
    }
}
