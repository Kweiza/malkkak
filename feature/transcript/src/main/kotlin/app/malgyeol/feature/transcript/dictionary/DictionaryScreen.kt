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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.database.DictionaryFormat
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.database.model.rulesFor
import app.malgyeol.core.ui.AppMenu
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

/** 용어 사전을 고치고, 이 녹음의 글에서 찾아 바꾼다. */
@Composable
internal fun DictionaryScreen(
    lines: List<TranscriptLine>,
    folderId: Long?,
    onReplace: (List<TextChange>) -> Unit,
    onClose: () -> Unit,
) {
    val viewModel = hiltViewModel<DictionaryViewModel>()
    val terms by viewModel.terms.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    var isReviewing by rememberSaveable { mutableStateOf(false) }
    val rules = remember(terms, folderId) { terms.orEmpty().rulesFor(folderId) }
    // 세는 동안은 null.
    val proposals by produceState<List<TermProposal>?>(null, lines, rules) {
        value = null
        value = withContext(Dispatchers.Default) { lines.proposals(rules) }
    }
    val found = proposals
    if (isReviewing && found != null) {
        TermReview(
            found,
            onReplace = { onReplace(it); onClose() },
            onClose = { isReviewing = false },
        )
    } else {
        TermList(terms ?: return, folders, folderId, found?.size, viewModel, onReview = { isReviewing = true }, onClose)
    }
    notice?.let { FileNoticeDialog(it) { viewModel.notice.value = null } }
}

@Composable
private fun TermList(
    terms: List<Term>,
    folders: List<Folder>,
    folderId: Long?,
    foundCount: Int?,
    viewModel: DictionaryViewModel,
    onReview: () -> Unit,
    onClose: () -> Unit,
) {
    // 고치는 용어의 번호. 새 용어는 0.
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    BackHandler(onBack = onClose)
    val list = rememberLazyListState()
    PageFrame(
        stringResource(R.string.dictionary), isScrolled = list.canScrollBackward, onClose,
        actions = { FileMenu(canExport = terms.isNotEmpty(), viewModel) },
    ) { insets ->
        LazyColumn(
            Modifier.fillMaxSize().padding(insets), list,
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, bottom = 24.dp),
        ) {
            item {
                Note(stringResource(R.string.dictionary_note))
                when {
                    terms.isEmpty() -> Unit
                    foundCount == null -> Note(stringResource(R.string.dictionary_counting))
                    foundCount == 0 -> Note(stringResource(R.string.dictionary_none_found))
                    else -> Button(onReview, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.dictionary_review, foundCount)) }
                }
                FilledTonalButton(
                    { editing = NEW_TERM.id },
                    Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.dictionary_add)) }
                if (terms.isNotEmpty()) SectionTitle(stringResource(R.string.dictionary_terms, terms.size))
            }
            itemsIndexed(terms, key = { _, term -> term.id }) { i, term ->
                PanelSlice(isFirst = i == 0, isLast = i == terms.lastIndex) {
                    val folder = folders.find { it.id == term.folderId }?.let { stringResource(R.string.dictionary_only_in, it.name) }
                    TitleAndDescription(
                        term.text,
                        listOfNotNull(term.heard.joinToString(", ").ifEmpty { stringResource(R.string.dictionary_no_heard) }, folder)
                            .joinToString("\n"),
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
            term, folders, folderId,
            onSave = viewModel::save,
            onDelete = { viewModel.delete(term.id) }.takeIf { term != NEW_TERM },
            onDismiss = { editing = null },
        )
    }
}

private val NEW_TERM = Term(id = 0, text = "", heard = emptyList(), folderId = null)

@Composable
private fun FileMenu(canExport: Boolean, viewModel: DictionaryViewModel) {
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
            // 파일 앱마다 CSV 의 형식을 다르게 적는다. 다 보이게 하고 내용으로 가린다.
            MenuItem(stringResource(R.string.dictionary_import), { isOpen = false; importer.launch(arrayOf("*/*")) })
            // 내보낼 용어가 없으면 그 줄도 없다.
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
        is FileNotice.Imported ->
            stringResource(R.string.dictionary_imported) to stringResource(R.string.dictionary_imported_body, notice.count)
        FileNotice.Unreadable -> stringResource(R.string.dictionary_unreadable) to stringResource(R.string.dictionary_unreadable_body)
        FileNotice.Exported -> stringResource(R.string.dictionary_exported) to stringResource(R.string.dictionary_exported_body)
        FileNotice.NotWritten -> stringResource(R.string.dictionary_not_written) to stringResource(R.string.dictionary_not_written_body)
    }
    NoticeDialog(title, body, onClose)
}
