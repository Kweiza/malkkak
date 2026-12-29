package app.malgyeol.feature.settings.models

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.inference.EngineAvailability
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.DEFAULT_TRANSCRIPTION_MODEL
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.DestructiveDialog
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.SwitchRow
import app.malgyeol.feature.settings.R

/** 휴대폰 안의 파일만 고르게 한다. 클라우드 파일은 고르는 순간 인터넷에서 내려온다. */
private class PickLocalFiles : OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

/** 되돌릴 수 없어 한 번 더 묻는 일. */
private enum class Question { DELETE, DISCARD }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsRoute(onClose: () -> Unit, viewModel: ModelsViewModel = hiltViewModel()) {
    val models by viewModel.models.collectAsStateWithLifecycle()
    val engine by viewModel.engine.collectAsStateWithLifecycle()
    val isWifiOnly by viewModel.isWifiOnly.collectAsStateWithLifecycle()
    val freeBytes by viewModel.freeBytes.collectAsStateWithLifecycle()
    val unknownFiles by viewModel.unknownFiles.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(PickLocalFiles()) { uris -> viewModel.install(uris.map { it.toString() }) }
    var asked by rememberSaveable { mutableStateOf<Pair<Question, ModelId>?>(null) }

    val onAction: (ModelId, ModelAction) -> Unit = { id, action ->
        when (action) {
            ModelAction.DOWNLOAD, ModelAction.RESUME, ModelAction.RETRY, ModelAction.REPAIR, ModelAction.UPDATE -> viewModel.download(id)
            // 확장자를 모르는 파일 앱이 많아 종류로 거르지 않는다. 맞는 파일인지는 크기와 해시로 안다.
            ModelAction.PICK_FILE -> picker.launch(arrayOf("*/*"))
            ModelAction.PAUSE -> viewModel.pause(id)
            ModelAction.CHECK -> viewModel.check(id)
            ModelAction.DISCARD -> asked = Question.DISCARD to id
            ModelAction.DELETE -> asked = Question.DELETE to id
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.models_title)) },
                navigationIcon = { BackButton(onClose) },
            )
        },
    ) { insets ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(insets)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenPadding)
                .padding(bottom = 24.dp),
        ) {
            val all = models ?: return@Column
            if (engine is EngineAvailability.NotIncluded) Note(stringResource(R.string.models_engine_missing))
            ModelSection(
                stringResource(R.string.models_section_transcription), all, ModelTask.TRANSCRIPTION, viewModel.canDownload, onAction,
            )
            if (DEFAULT_TRANSCRIPTION_MODEL == null) Note(stringResource(R.string.models_choice_note))
            ModelSection(
                stringResource(R.string.models_section_diarization), all, ModelTask.DIARIZATION, viewModel.canDownload, onAction,
            )
            SectionTitle(stringResource(R.string.models_section_install))
            if (viewModel.canDownload) {
                Panel {
                    SwitchRow(
                        stringResource(R.string.models_wifi_title), stringResource(R.string.models_wifi_body),
                        isWifiOnly, viewModel::setWifiOnly,
                    )
                }
            }
            Note(stringResource(if (viewModel.canDownload) R.string.models_note_online else R.string.models_note_offline))
            freeBytes?.let { Note(stringResource(R.string.models_free, LocalResources.current.sizeText(it))) }
            SectionTitle(stringResource(R.string.models_section_license))
            ModelLicenses(all.map(ModelStatus::spec))
        }
    }

    asked?.let { (question, id) ->
        val name = stringResource(id.title)
        val dismiss = { asked = null }
        when (question) {
            Question.DELETE -> DestructiveDialog(
                stringResource(R.string.models_delete_title), stringResource(R.string.models_delete_body, name),
                stringResource(R.string.models_delete), { viewModel.delete(id) }, dismiss,
            )
            Question.DISCARD -> DestructiveDialog(
                stringResource(R.string.models_discard_title), stringResource(R.string.models_discard_body, name),
                stringResource(R.string.models_discard), { viewModel.discard(id) }, dismiss,
            )
        }
    }
    if (unknownFiles.isNotEmpty()) {
        NoticeDialog(
            stringResource(R.string.models_unknown_title),
            stringResource(R.string.models_unknown_body, unknownFiles.joinToString("\n")),
            viewModel::dismissUnknownFiles,
        )
    }
}

@Composable
private fun ModelSection(
    title: String,
    models: List<ModelStatus>,
    task: ModelTask,
    canDownload: Boolean,
    onAction: (ModelId, ModelAction) -> Unit,
) {
    val rows = models.filter { it.spec.id.task == task }
    SectionTitle(title)
    Panel {
        rows.forEachIndexed { index, status ->
            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.outlineVariant)
            ModelRow(status, status.actions(canDownload), onAction = { onAction(status.spec.id, it) })
        }
    }
}
