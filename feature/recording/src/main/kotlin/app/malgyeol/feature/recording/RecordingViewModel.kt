package app.malgyeol.feature.recording

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.audio.device.Microphone
import app.malgyeol.core.audio.device.MicrophoneCatalog
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.RecorderState
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.Trash
import app.malgyeol.core.database.model.Marker
import app.malgyeol.core.database.model.MarkerKind
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

@HiltViewModel
class RecordingViewModel @Inject constructor(
    val recorder: Recorder,
    internal val requests: RecordingRequests,
    private val repository: RecordingRepository,
    private val edits: EditRunner,
    catalog: MicrophoneCatalog,
    trash: Trash,
) : ViewModel() {
    @OptIn(ExperimentalCoroutinesApi::class)
    val markers: StateFlow<List<Marker>> = recorder.state
        .map { (it as? RecorderState.Active)?.recordingId }
        .distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else repository.observeDetail(id) }
        .map { it?.markers.orEmpty() }
        .whileVisible(emptyList())

    val microphones: StateFlow<List<Microphone>> = catalog.microphones.whileVisible(emptyList())

    /** 휴지통을 비우면 공간이 생긴다. */
    val hasTrash: StateFlow<Boolean> = trash.observeCount().map { it > 0 }.whileVisible(false)

    /**
     * 적었으면 true. 적을 때까지는 쓰던 메모([Recorder.draftMemo])로 두어, 끝내 적지 못해도 녹음이 끝날 때 한 번 더 적는다.
     */
    suspend fun saveMemo(text: String, positionMillis: Long): Boolean {
        // 그 사이에 녹음이 끝났으면 쓰던 메모를 녹음기가 이미 적었다.
        val id = (recorder.state.value as? RecorderState.Active)?.recordingId ?: return true
        val now = System.currentTimeMillis()
        return edits.run {
            repository.addMarker(id, positionMillis, MarkerKind.MEMO, text.trim(), now)
            // 기다리던 화면이 그 사이 사라져도 비운다. 남아 있으면 녹음이 끝날 때 또 적는다.
            recorder.draftMemo("", positionMillis)
        } != null
    }

    private fun <T> kotlinx.coroutines.flow.Flow<T>.whileVisible(initial: T) =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)
}
