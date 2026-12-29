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
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.panel
import app.malgyeol.core.ui.panelSliceShape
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

@OptIn(ExperimentalMaterial3Api::class)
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
    var editing by remember { mutableStateOf<Term?>(null) }
    BackHandler(onBack = onClose)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.dictionary), style = MaterialTheme.typography.titleMedium) },
                navigationIcon = { BackButton(onClose) },
                actions = { FileMenu(canExport = terms.isNotEmpty(), viewModel) },
            )
        },
    ) { insets ->
        LazyColumn(
            Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, bottom = 24.dp),
        ) {
            item {
                Note(stringResource(R.string.dictionary_note))
                if (terms.isNotEmpty()) {
                    Button(onReview, Modifier.fillMaxWidth(), enabled = foundCount != null && foundCount > 0) {
                        Text(
                            when (foundCount) {
                                null -> stringResource(R.string.dictionary_counting)
                                0 -> stringResource(R.string.dictionary_none_found)
                                else -> stringResource(R.string.dictionary_review, foundCount)
                            },
                        )
                    }
                }
                OutlinedButton({ editing = Term(id = 0, text = "", heard = emptyList(), folderId = null) }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.dictionary_add))
                }
                if (terms.isNotEmpty()) SectionTitle(stringResource(R.string.dictionary_terms, terms.size))
            }
            itemsIndexed(terms, key = { _, term -> term.id }) { i, term ->
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = panelSliceShape(isFirst = i == 0, isLast = i == terms.lastIndex),
                    color = MaterialTheme.colorScheme.panel,
                ) {
                    val folder = folders.find { it.id == term.folderId }?.let { stringResource(R.string.dictionary_only_in, it.name) }
                    TitleAndDescription(
                        term.text,
                        listOfNotNull(term.heard.joinToString(", ").ifEmpty { stringResource(R.string.dictionary_no_heard) }, folder)
                            .joinToString("\n"),
                        Modifier
                            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.dictionary_edit)) { editing = term }
                            .heightIn(min = 64.dp)
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
    editing?.let { term ->
        TermDialog(
            term, folders, folderId,
            onSave = viewModel::save,
            onDelete = { viewModel.delete(term.id) }.takeIf { term.id != 0L },
            onDismiss = { editing = null },
        )
    }
}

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
        DropdownMenu(isOpen, { isOpen = false }, shape = MaterialTheme.shapes.medium) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.dictionary_import)) },
                // 파일 앱마다 CSV 의 형식을 다르게 적는다. 다 보이게 하고 내용으로 가린다.
                onClick = { isOpen = false; importer.launch(arrayOf("*/*")) },
            )
            for ((format, exporter) in exporters) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.dictionary_export, format.name)) },
                    enabled = canExport,
                    onClick = { isOpen = false; exporter.launch("$fileName.${format.extension}") },
                )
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
