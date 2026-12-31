package app.malgyeol.feature.transcript

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.database.model.UndoResult
import app.malgyeol.core.database.model.lines
import app.malgyeol.feature.transcript.dictionary.DictionaryScreen
import app.malgyeol.feature.transcript.dictionary.OpenRecording
import app.malgyeol.feature.transcript.dictionary.TermSaver
import app.malgyeol.feature.transcript.dictionary.offerText
import app.malgyeol.feature.transcript.playback.RepeatRange

/** 목록 위에 여는 화면. */
internal enum class Opened { NOTHING, EDITOR, HISTORY, DICTIONARY }

/**
 * @param found 있으면 이 줄을 보이고 재생 위치도 거기 둔다.
 * @param onInstallModels 없는 모델을 갖추러 간다.
 * @param onManageModels 모델 때문에 실패해 살피러 간다.
 */
@Composable
fun TranscriptRoute(
    recordingId: String,
    found: FoundPlace?,
    onClose: () -> Unit,
    onExport: () -> Unit,
    onInstallModels: () -> Unit,
    onManageModels: () -> Unit,
) {
    val viewModel = hiltViewModel<TranscriptViewModel, TranscriptViewModel.Factory>(key = recordingId) {
        it.create(recordingId, found)
    }
    val detail by viewModel.detail.collectAsStateWithLifecycle()
    val page by viewModel.page.collectAsStateWithLifecycle()
    val edits by viewModel.history.collectAsStateWithLifecycle()
    val playback by viewModel.player.state.collectAsStateWithLifecycle()
    var opened by rememberSaveable { mutableStateOf(Opened.NOTHING) }
    var openedLine by rememberSaveable { mutableStateOf<Long?>(null) }
    // 고친 자리에서 권한 것을 받아들여 연 단어.
    var draft by rememberSaveable(stateSaver = TermSaver) { mutableStateOf<Term?>(null) }
    val open = { it: Opened, lineId: Long? ->
        openedLine = lineId
        draft = null
        // 단어장을 고치고 돌아온 뒤에 그 전의 단어장으로 권한 것을 받아들이면 그 사이 고친 것을 덮는다.
        if (it == Opened.DICTIONARY) viewModel.notice.value = null
        opened = it
    }
    val back = { opened = Opened.NOTHING }
    val snackbar = remember { SnackbarHostState() }
    val list = rememberLazyListState()
    EditNotices(viewModel, snackbar, onAddWord = { draft = it; opened = Opened.DICTIONARY })

    if (detail == DetailState.Deleted) LaunchedEffect(Unit) { onClose() }
    val shown = (detail as? DetailState.Shown)?.detail
    when (opened) {
        Opened.NOTHING -> ReadingScreen(viewModel, shown, page, edits, list, snackbar, onClose, onExport, onInstallModels, onManageModels, open)
        Opened.EDITOR -> {
            // 다시 켜진 앱은 전사를 아직 읽지 못했을 수 있다.
            val read = page ?: return
            val close = { viewModel.player.stopRepeating(); back() }
            val line = read.line(openedLine)
            if (line == null) {
                // 줄을 나누면 이 줄은 없어진다. 나눴다는 답보다 바뀐 목록이 먼저 올 수도 있다.
                LaunchedEffect(Unit) { close() }
                return
            }
            LineEditor(
                line,
                isRepeating = playback.isPlaying && playback.repeat != null,
                onListen = { if (it) viewModel.player.playRepeating(line.range()) else viewModel.player.run { stopRepeating(); pause() } },
                onSave = { viewModel.setText(line.id, it) },
                onSplit = { viewModel.split(line.id, it) },
                onClose = close,
            )
        }
        Opened.HISTORY -> HistoryScreen(
            edits = openedLine.let { id -> if (id == null) edits else edits.filter { edit -> edit.change.lines.any { it.lineId == id } } },
            snackbar, viewModel::undo, back,
        )
        Opened.DICTIONARY -> DictionaryScreen(
            OpenRecording(page?.lines.orEmpty(), shown?.recording?.folderId, viewModel::replaceTerms), draft, back,
        )
    }
}

internal fun TranscriptLine.range() = RepeatRange(startMillis, endMillis)

/** 고친 것을 알리고 바로 되돌릴 길을 준다. 고친 말을 자주 쓰는 단어에 넣을 만하면 함께 권한다. */
@Composable
private fun EditNotices(viewModel: TranscriptViewModel, snackbar: SnackbarHostState, onAddWord: (Term) -> Unit) {
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val shown = notice ?: return
    val undo = stringResource(R.string.transcript_undo)
    val message = stringResource(
        when (shown) {
            is EditNotice.Done -> shown.kind.message
            is EditNotice.Undone -> when (shown.result) {
                UndoResult.ALL -> R.string.transcript_undo_all
                UndoResult.PARTLY -> R.string.transcript_undo_partly
                UndoResult.NOTHING -> R.string.transcript_undo_nothing
            }
        },
    )
    val draft = (shown as? EditNotice.Done)?.draft
    val offer = draft?.let { WordOffer(LocalResources.current.offerText(it)) { onAddWord(it) } }
    LaunchedEffect(shown) {
        val result = snackbar.showSnackbar(EditSnackbar(message, undo.takeIf { shown is EditNotice.Done }, offer))
        if (result == SnackbarResult.ActionPerformed && shown is EditNotice.Done) viewModel.undo(shown.editId)
        viewModel.notice.compareAndSet(shown, null)
    }
}

private val DoneKind.message: Int
    get() = when (this) {
        DoneKind.TEXT -> R.string.transcript_done_text
        DoneKind.TERMS -> R.string.transcript_done_terms
        DoneKind.REVERTED -> R.string.transcript_done_reverted
        DoneKind.SPEAKER -> R.string.transcript_done_speaker
        DoneKind.SPLIT -> R.string.transcript_done_split
        DoneKind.RENAME -> R.string.transcript_done_rename
        DoneKind.MERGE -> R.string.transcript_done_merge
        DoneKind.UNMERGE -> R.string.transcript_done_unmerge
    }
