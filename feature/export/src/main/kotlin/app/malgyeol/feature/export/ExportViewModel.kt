package app.malgyeol.feature.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.export.ExportDocument
import app.malgyeol.core.export.ExportOptions
import app.malgyeol.core.export.ExportSpeaker
import app.malgyeol.core.export.exportFileName
import app.malgyeol.core.export.render
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 녹음의 전사 결과를 내보낼 꼴로 준다. 결과가 없으면 null 이고, 그러면 화면은 소리만 내보낸다. */
fun interface TranscriptsForExport {
    fun observe(recordingId: String): Flow<ExportDocument?>
}

internal data class ExportState(
    val title: String,
    /** 파일이 없거나 아직 마무리하지 못한 녹음이면 null. */
    val audio: AudioToExport?,
    val document: ExportDocument?,
) {
    val hasText: Boolean get() = document != null && document.utterances.isNotEmpty()
    val hasSpeakers: Boolean get() = document != null && document.utterances.any { it.speaker != ExportSpeaker.NotSeparated }
    val hasEdits: Boolean get() = document != null && document.utterances.any { it.editedText != null }
}

internal enum class ExportProgress { IDLE, WORKING, SAVED, FAILED }

@HiltViewModel(assistedFactory = ExportViewModel.Factory::class)
internal class ExportViewModel @AssistedInject constructor(
    @Assisted private val recordingId: String,
    @param:ApplicationContext private val context: Context,
    repository: RecordingRepository,
    transcripts: TranscriptsForExport,
    private val files: RecordingFiles,
    private val writer: ExportWriter,
    @IoDispatcher io: CoroutineDispatcher,
) : ViewModel() {
    /** 녹음이 지워졌거나 아직 읽지 못했으면 null. */
    val state: StateFlow<ExportState?> = combine(
        repository.observeDetail(recordingId).map { it?.recording }.map { recording ->
            recording to recording?.takeIf { it.state == RecordingState.SAVED }?.let { files.audioToExport(recordingId) }
        }.flowOn(io),
        transcripts.observe(recordingId),
    ) { (recording, audio), document ->
        recording?.let { ExportState(it.title, audio, document) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _choice = MutableStateFlow<ExportChoice>(ExportChoice.Audio)
    val choice: StateFlow<ExportChoice> = _choice.asStateFlow()

    private val _options = MutableStateFlow(ExportOptions())
    val options: StateFlow<ExportOptions> = _options.asStateFlow()

    private val _progress = MutableStateFlow(ExportProgress.IDLE)
    val progress: StateFlow<ExportProgress> = _progress.asStateFlow()

    fun choose(choice: ExportChoice) {
        _choice.value = choice
    }

    fun change(edit: (ExportOptions) -> ExportOptions) = _options.update(edit)

    fun acknowledge() {
        _progress.value = ExportProgress.IDLE
    }

    /** 고른 것의 이름과 내용. 내보낼 수 없으면 null. */
    fun payload(): ExportPayload? {
        val state = state.value ?: return null
        val fallback = context.getString(R.string.export_untitled)
        return when (val choice = choice.value) {
            ExportChoice.Audio -> state.audio?.let {
                ExportPayload.Stored(exportFileName(state.title, it.extension, fallback), it.mimeType, it.file)
            }
            is ExportChoice.Text -> state.document?.takeIf { state.hasText }?.let {
                val (options, labels) = options.value to context.resources.exportLabels()
                ExportPayload.Written(exportFileName(state.title, choice.format.extension, fallback), choice.format.mimeType) {
                    it.render(choice.format, options, labels)
                }
            }
        }
    }

    /** @param payload 자리를 고르는 사이에 앱이 다시 떠서 무엇을 쓰려 했는지 잊었으면 null. 어림해서 쓰지 않는다. */
    fun save(payload: ExportPayload?, target: Uri) = work(ExportProgress.SAVED) {
        writer.save(payload ?: throw IOException("무엇을 쓸지 모른다"), target)
    }

    fun share(payload: ExportPayload, open: (Intent) -> Unit) = work(ExportProgress.IDLE) { open(writer.share(payload)) }

    private fun work(whenDone: ExportProgress, action: suspend () -> Unit) {
        if (_progress.value == ExportProgress.WORKING) return
        _progress.value = ExportProgress.WORKING
        viewModelScope.launch {
            _progress.value = try {
                action()
                whenDone
            } catch (e: IOException) {
                Log.w("Export", "내보내지 못했다: ${e.withoutMessage()}")
                ExportProgress.FAILED
            }
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(recordingId: String): ExportViewModel
    }
}
