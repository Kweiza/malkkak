package app.malgyeol.feature.transcript

import android.content.ClipData
import android.content.ClipDescription
import android.os.PersistableBundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.database.model.Marker
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.processing.StartChoice
import app.malgyeol.core.ui.DestructiveDialog
import app.malgyeol.core.ui.NoticeDialog
import java.io.Serializable
import kotlinx.coroutines.launch
import app.malgyeol.core.ui.R as UiR

/** 읽는 화면 위에 여는 창. 한 번에 하나만 연다. */
internal sealed interface Overlay : Serializable {
    data class Line(val lineId: Long) : Overlay

    /** 자주 쓰는 단어로 바꿔 적은 곳 하나. */
    data class Word(val changeId: Int) : Overlay

    /** 한 칸에서 바꿔 적은 곳 모두. */
    data class Words(val rowKey: String) : Overlay
    data object Speakers : Overlay
    data class PickSpeaker(val lineIds: Set<Long>) : Overlay

    /** 화자를 어떻게 나누는지 알린다. */
    data object SplitHelp : Overlay
    data class DeleteMemo(val markerId: Long) : Overlay
    data object Restart : Overlay

    /** 무엇으로 전사했는지. */
    data object MadeWith : Overlay

    /** 화자를 나누기로 해 두었는데 그 모델이 없다. */
    data class NoSpeakerModel(val choice: StartChoice) : Overlay
}

/** 듣는 일은 창이 아니라 화면이 맡는다. 재생하면 목록이 따라가야 하고, 녹음하는 중에는 재생하지 않는다. */
internal class Listening(val playFrom: (Long) -> Unit, val repeat: (TranscriptLine) -> Unit)

/**
 * @param onOpen 다른 창으로 바꾼다.
 * @param onClose 지금 창을 닫는다. 창에서 고른 일이 이미 다른 창을 열었으면 그것은 그대로 둔다.
 */
@Composable
internal fun Overlays(
    overlay: Overlay,
    viewModel: TranscriptViewModel,
    page: TranscriptPage?,
    markers: List<Marker>,
    setup: ProcessingSetup?,
    listening: Listening,
    onStart: (StartChoice) -> Unit,
    onInstallModels: () -> Unit,
    onOpenScreen: (Opened, Long?) -> Unit,
    onOpen: (Overlay) -> Unit,
    onClose: () -> Unit,
) {
    when (overlay) {
        Overlay.MadeWith -> MadeWithSheet(viewModel.madeWith.collectAsStateWithLifecycle().value, onClose)
        Overlay.Restart -> if (setup != null) RestartDialog(setup.defaultStyle, setup.wordCount, onStart, onClose)
        is Overlay.NoSpeakerModel -> NoSpeakerModelDialog({ viewModel.transcribe(overlay.choice) }, onInstallModels, onClose)
        is Overlay.DeleteMemo -> markers.find { it.id == overlay.markerId }?.let { memo ->
            DestructiveDialog(
                stringResource(R.string.transcript_memo_delete_title), stringResource(R.string.transcript_memo_delete_body, memo.text.orEmpty()),
                stringResource(UiR.string.ui_delete), onConfirm = { viewModel.editor.deleteMarker(memo.id) }, onDismiss = onClose,
            )
        }
        Overlay.SplitHelp -> NoticeDialog(
            stringResource(R.string.transcript_speaker_split), stringResource(R.string.transcript_speaker_split_how), onClose,
        )
        else -> if (page != null) PageOverlays(overlay, viewModel, page, isLocked = setup?.isWorking != false, listening, onOpenScreen, onOpen, onClose)
    }
}

/** 전사를 다 읽은 뒤에만 열리는 창. */
@Composable
private fun PageOverlays(
    overlay: Overlay,
    viewModel: TranscriptViewModel,
    page: TranscriptPage,
    isLocked: Boolean,
    listening: Listening,
    onOpenScreen: (Opened, Long?) -> Unit,
    onOpen: (Overlay) -> Unit,
    onClose: () -> Unit,
) {
    fun canEdit(line: TranscriptLine) = page.isEditable && line.isEditable && !isLocked
    when (overlay) {
        is Overlay.Line -> page.line(overlay.lineId)?.let { line ->
            val copy = rememberCopy()
            LineSheet(line, canEdit(line), onDismiss = onClose, onChoose = { task ->
                when (task) {
                    LineTask.EDIT -> onOpenScreen(Opened.EDITOR, line.id)
                    LineTask.HISTORY -> onOpenScreen(Opened.HISTORY, line.id)
                    LineTask.SPEAKER -> onOpen(Overlay.PickSpeaker(setOf(line.id)))
                    LineTask.SELECT -> viewModel.selection.value = LineSelection(setOf(line.id))
                    LineTask.RESTORE -> viewModel.restoreText(line.id)
                    LineTask.BOOKMARK -> viewModel.addBookmark(line.startMillis)
                    LineTask.REPEAT -> listening.repeat(line)
                    LineTask.COPY -> copy(line)
                }
            })
        }
        is Overlay.Words -> page.rows.find { it.key == overlay.rowKey }?.let { row ->
            WordsSheet(row, onChoose = { onOpen(Overlay.Word(it.id)) }, onClose)
        }
        is Overlay.Word -> page.wordOf(overlay.changeId)?.let { (row, word) ->
            WordSheet(
                row, word, page.countOf(word.change.word), canEdit(row.line),
                onPlay = { listening.playFrom(row.startOf(word.start)) }, viewModel::revertWords, onClose,
            )
        }
        Overlay.Speakers -> SpeakersSheet(
            page, viewModel::renameSpeaker, viewModel::mergeSpeakers, viewModel::unmergeSpeaker,
            onSplit = { viewModel.selection.value = LineSelection(speakerId = it.id); onOpen(Overlay.SplitHelp) },
            onDismiss = onClose,
        )
        is Overlay.PickSpeaker -> SpeakerPickSheet(
            stringResource(R.string.transcript_speaker_pick, overlay.lineIds.size),
            page.transcript.speakers,
            canRestore = overlay.lineIds.any { page.line(it)?.isSpeakerEdited == true },
            onPick = { viewModel.setSpeaker(overlay.lineIds, it); viewModel.selection.value = null },
            onDismiss = onClose,
        )
        else -> Unit
    }
}

@Composable
private fun rememberCopy(): (TranscriptLine) -> Unit {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    return { scope.launch { clipboard.setClipEntry(it.toClip()) } }
}

/** 회의 내용이 복사 알림의 미리보기에 드러나지 않게 한다. */
private fun TranscriptLine.toClip() = ClipEntry(
    ClipData.newPlainText("", text).apply {
        description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    },
)
