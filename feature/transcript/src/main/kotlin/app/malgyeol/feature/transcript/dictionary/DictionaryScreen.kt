package app.malgyeol.feature.transcript.dictionary

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.database.DictionaryFormat
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.database.model.rulesFor
import app.malgyeol.core.database.model.toTermText
import app.malgyeol.core.ui.AppDialog
import app.malgyeol.core.ui.AppMenu
import app.malgyeol.core.ui.BarSearchField
import app.malgyeol.core.ui.DialogAction
import app.malgyeol.core.ui.DialogText
import app.malgyeol.core.ui.MenuItem
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.core.ui.PageFrame
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.PanelSlice
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.feature.transcript.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.malgyeol.core.ui.R as UiR

/** 단어장 위에 여는 화면. */
private enum class DictionaryPage { LIST, PASTE, REVIEW }

/** 단어장을 연 녹음. 이미 전사한 [lines] 에서도 찾아 바꿀 수 있다. */
internal class OpenRecording(val lines: List<TranscriptLine>, val folderId: Long?, val onReplace: (List<TextChange>) -> Unit)

/** 설정에서 여는 단어장. */
@Composable
fun DictionaryRoute(onClose: () -> Unit) = DictionaryScreen(recording = null, onClose)

/** 자주 쓰는 단어를 고치고, [recording] 이 있으면 그 글에서 찾아 바꾼다. */
@Composable
internal fun DictionaryScreen(recording: OpenRecording?, onClose: () -> Unit) {
    val viewModel = hiltViewModel<DictionaryViewModel>()
    val terms by viewModel.terms.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(DictionaryPage.LIST) }
    // 방금 저장한 단어. 이 녹음에 바꿀 곳이 있으면 바꿀지 묻는다.
    var saved by rememberSaveable { mutableStateOf<String?>(null) }
    // 바꿀 곳을 이 단어의 것만 보여 준다. null 이면 모두.
    var reviewed by rememberSaveable { mutableStateOf<String?>(null) }
    val lines = recording?.lines.orEmpty()
    val rules = remember(terms, recording?.folderId) { terms.orEmpty().rulesFor(recording?.folderId) }
    // 세는 동안은 null.
    val found by produceState<List<TermProposal>?>(null, lines, rules) {
        value = null
        value = withContext(Dispatchers.Default) { lines.proposals(rules) }
    }
    fun placesOf(term: String?) = found?.let { all -> if (term == null) all else all.filter { it.match.replacement == term } }
    val review = { term: String? -> saved = null; reviewed = term; page = DictionaryPage.REVIEW }
    when (page) {
        DictionaryPage.LIST -> TermList(
            terms ?: return, recording, found?.size, viewModel,
            onSaved = { saved = it }, onReview = { review(null) }, onPaste = { page = DictionaryPage.PASTE }, onClose,
        )
        DictionaryPage.PASTE -> {
            val pasted by viewModel.pasted.collectAsStateWithLifecycle()
            val back = { page = DictionaryPage.LIST }
            PasteScreen(pasted, { viewModel.pasted.value = it }, onImport = { viewModel.importPasted(it); back() }, back)
        }
        DictionaryPage.REVIEW -> TermReview(
            placesOf(reviewed) ?: return,
            onReplace = { recording?.onReplace(it); onClose() },
            onClose = { page = DictionaryPage.LIST },
        )
    }
    saved?.let { term ->
        val places = placesOf(term)?.size ?: 0
        if (places > 0) ApplyDialog(term, places, onReview = { review(term) }, onDismiss = { saved = null })
    }
    notice?.let { FileNoticeDialog(it) { viewModel.notice.value = null } }
}

/** 새 단어는 다음 전사부터 쓴다. 지금 보는 녹음에도 쓸지는 사람이 정한다. */
@Composable
private fun ApplyDialog(term: String, places: Int, onReview: () -> Unit, onDismiss: () -> Unit) = AppDialog(
    stringResource(R.string.dictionary_apply_title), onDismiss,
    confirm = DialogAction(stringResource(R.string.dictionary_apply_review), onClick = onReview),
    dismiss = DialogAction(stringResource(R.string.dictionary_apply_later), onClick = onDismiss),
) { DialogText(stringResource(R.string.dictionary_apply_body, term, places)) }

@Composable
private fun TermList(
    terms: List<Term>,
    recording: OpenRecording?,
    foundCount: Int?,
    viewModel: DictionaryViewModel,
    onSaved: (String) -> Unit,
    onReview: () -> Unit,
    onPaste: () -> Unit,
    onClose: () -> Unit,
) {
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val unlisted by viewModel.unlisted.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    // 고치는 단어의 번호. 새 단어는 0.
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    // null 이면 찾는 중이 아니다.
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    val finding = query
    val shown = remember(terms, finding) { terms.matching(finding.orEmpty()) }
    val leave = { if (query == null) onClose() else query = null }
    BackHandler(onBack = leave)
    val list = rememberLazyListState()
    PageFrame(
        stringResource(R.string.dictionary), isScrolled = list.canScrollBackward, leave,
        actions = {
            if (finding == null) {
                if (terms.isNotEmpty()) {
                    IconButton({ query = "" }) { Icon(painterResource(UiR.drawable.ic_search), stringResource(R.string.dictionary_search)) }
                }
                ManyMenu(canExport = terms.isNotEmpty(), viewModel, onPaste)
            }
        },
        search = finding?.let { { BarSearchField(it, { typed -> query = typed }, stringResource(R.string.dictionary_search)) } },
    ) { insets ->
        LazyColumn(
            Modifier.fillMaxSize().padding(insets), list,
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, bottom = 24.dp),
        ) {
            if (finding == null) {
                item {
                    Note(stringResource(R.string.dictionary_note))
                    if (recording == null) Note(stringResource(R.string.dictionary_note_elsewhere))
                    else if (terms.isNotEmpty()) FoundInRecording(foundCount, onReview)
                    FilledTonalButton(
                        { editing = NEW_TERM.id },
                        Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.dictionary_add)) }
                    if (terms.isNotEmpty()) SectionTitle(stringResource(R.string.dictionary_terms, terms.size))
                }
            } else if (shown.isEmpty()) {
                item { Note(stringResource(R.string.dictionary_search_none)) }
            }
            itemsIndexed(shown, key = { _, term -> term.id }) { i, term ->
                PanelSlice(isFirst = i == 0, isLast = i == shown.lastIndex) {
                    val folder = folders.find { it.id == term.folderId }?.let { stringResource(R.string.dictionary_only_in, it.name) }
                    val heard = term.heard.joinToString(", ").ifEmpty { null }
                        ?: stringResource(R.string.dictionary_no_heard).takeIf { term.text.needsReading() }
                    // 한도가 없던 때에 넣은 것.
                    val refusal = unlisted[term.id]?.let { stringResource(R.string.dictionary_unlisted, resources.refusalText(it)) }
                    TitleAndDescription(
                        term.text,
                        listOfNotNull(heard, folder, refusal).joinToString("\n").ifEmpty { null },
                        Modifier
                            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.dictionary_edit)) { editing = term.id }
                            .fillMaxWidth()
                            .heightIn(min = 64.dp)
                            .padding(horizontal = PanelPadding, vertical = 12.dp),
                    )
                }
            }
        }
    }
    editing?.let { id -> if (id == NEW_TERM.id) NEW_TERM else terms.find { it.id == id } }?.let { term ->
        TermDialog(
            term, folders, recording?.folderId,
            onSave = { edited, onDone ->
                viewModel.save(edited) {
                    if (it == null) onSaved(edited.text.toTermText())
                    onDone(it)
                }
            },
            onDelete = { viewModel.delete(term.id) }.takeIf { term != NEW_TERM },
            onDismiss = { editing = null },
        )
    }
}

/** @param count 세는 동안은 null. */
@Composable
private fun FoundInRecording(count: Int?, onReview: () -> Unit) = when (count) {
    null -> Note(stringResource(R.string.dictionary_counting))
    0 -> Note(stringResource(R.string.dictionary_none_found))
    else -> Button(onReview, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.dictionary_review, count)) }
}

private val NEW_TERM = Term(id = 0, text = "", heard = emptyList(), folderId = null)

/** 여러 단어를 한꺼번에 넣거나 내보낸다. */
@Composable
private fun ManyMenu(canExport: Boolean, viewModel: DictionaryViewModel, onPaste: () -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(viewModel::importFrom) }
    val exporters = DictionaryFormat.entries.associateWith { format ->
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(format.mimeType)) { uri ->
            uri?.let { viewModel.exportTo(it, format) }
        }
    }
    val fileName = stringResource(R.string.dictionary_file_name)
    Box {
        IconButton({ isOpen = true }) { Icon(painterResource(UiR.drawable.ic_more), stringResource(UiR.string.ui_more)) }
        AppMenu(isOpen, { isOpen = false }) {
            MenuItem(stringResource(R.string.dictionary_paste), { isOpen = false; onPaste() })
            // 파일 앱마다 CSV 의 형식을 다르게 적는다. 다 보이게 하고 내용으로 가린다.
            MenuItem(stringResource(R.string.dictionary_import), { isOpen = false; importer.launch(arrayOf("*/*")) })
            // 내보낼 단어가 없으면 그 줄도 없다.
            if (canExport) {
                for ((format, exporter) in exporters) {
                    MenuItem(
                        stringResource(R.string.dictionary_export, format.name),
                        { isOpen = false; exporter.launch("$fileName.${format.extension}") },
                    )
                }
            }
        }
    }
}

@Composable
private fun FileNoticeDialog(notice: FileNotice, onClose: () -> Unit) {
    val (title, body) = when (notice) {
        is FileNotice.Imported -> {
            val saved = notice.result.saved
            val title = if (saved > 0) stringResource(R.string.dictionary_imported, saved) else stringResource(R.string.dictionary_imported_none)
            title to LocalResources.current.importText(notice.result, notice.isKept)
        }
        FileNotice.Unreadable -> stringResource(R.string.dictionary_unreadable) to stringResource(R.string.dictionary_unreadable_body)
        FileNotice.Exported -> stringResource(R.string.dictionary_exported) to stringResource(R.string.dictionary_exported_body)
        FileNotice.NotWritten -> stringResource(R.string.dictionary_not_written) to stringResource(R.string.dictionary_not_written_body)
    }
    NoticeDialog(title, body, onClose)
}
