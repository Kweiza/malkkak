package app.malgyeol.feature.recording

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.audio.device.Microphone
import app.malgyeol.core.audio.device.MicrophoneCatalog
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.RecorderState
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.Trash
import app.malgyeol.core.database.model.Marker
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
    repository: RecordingRepository,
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

    private fun <T> kotlinx.coroutines.flow.Flow<T>.whileVisible(initial: T) =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)
}
