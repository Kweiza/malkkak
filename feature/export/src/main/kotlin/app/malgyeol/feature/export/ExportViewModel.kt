package app.malgyeol.feature.export

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.document.Document
import app.malgyeol.core.document.Documents
import app.malgyeol.core.export.exportFileName
import app.malgyeol.core.export.render
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 녹음의 전사 결과와 북마크, 메모를 내보낼 꼴로 준다. 끝까지 전사하지 않았으면 발화가 비어 있다. 녹음이 없으면 null. */
fun interface TranscriptsForExport {
    fun observe(recordingId: String): Flow<ExportVersions?>
}

@HiltViewModel(assistedFactory = ExportViewModel.Factory::class)
internal class ExportViewModel @AssistedInject constructor(
    @Assisted private val recordingId: String,
    @param:ApplicationContext private val context: Context,
    repository: RecordingRepository,
    transcripts: TranscriptsForExport,
    private val files: RecordingFiles,
    private val documents: Documents,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    private val picks = MutableStateFlow(ExportPicks())

    /** 녹음이 지워졌거나 아직 읽지 못했으면 null. */
    val state: StateFlow<ExportState?> = combine(
        repository.observeDetail(recordingId).map { it?.recording }.map { recording ->
            recording to recording?.takeIf { it.state == RecordingState.SAVED }?.let { files.audioToExport(recordingId) }
        }.flowOn(io),
        transcripts.observe(recordingId),
        picks,
    ) { (recording, audio), versions, picks ->
        if (recording == null || versions == null) return@combine null
        val hasSound = recording.hasSound || recording.state != RecordingState.SAVED
        ExportState(ExportSource(recording.title, hasSound, audio, versions), picks)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 쓰거나 공유할 것을 만드는 중. */
    val isWorking: Flow<Boolean> = documents.isBusy

    fun pick(change: (ExportPicks) -> ExportPicks) = picks.update(change)

    /** 고른 것의 이름과 내용. 내보낼 수 없으면 null. */
    fun document(): Document? {
        // 화면이 다시 그려지기 전에 눌러도 방금 고른 대로 내보낸다.
        val state = state.value?.let { ExportState(it.source, picks.value) }?.takeIf { it.canExport } ?: return null
        fun name(extension: String) = exportFileName(state.source.title, extension, fallback = context.getString(R.string.export_untitled))
        return when (val choice = state.choice) {
            ExportChoice.Audio -> state.source.audio?.let { Document.Stored(name(it.extension), it.mimeType, it.file) }
            is ExportChoice.Text -> {
                val labels = context.resources.exportLabels()
                Document.Written(name(choice.format.extension), choice.format.mimeType) {
                    state.source.versions[state.version].render(choice.format, state.options, labels)
                }
            }
        }
    }

    fun save() {
        val document = document() ?: return
        viewModelScope.launch { documents.save(document) }
    }

    fun share(open: (Intent) -> Unit) {
        val document = document() ?: return
        viewModelScope.launch { documents.share(document) { open(withContext(io) { context.shareIntent(it) }) } }
    }

    @AssistedFactory
    interface Factory {
        fun create(recordingId: String): ExportViewModel
    }
}
