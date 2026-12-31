package app.malgyeol.feature.settings.models

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.core.ui.DestructiveDialog
import app.malgyeol.core.ui.MenuAction
import app.malgyeol.core.ui.MoreMenu
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.PanelDivider
import app.malgyeol.core.ui.RecordOnlyPanel
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.sizeText
import app.malgyeol.feature.settings.R
import app.malgyeol.feature.settings.SettingsPage
import app.malgyeol.core.ui.R as UiR

/** 휴대폰 안의 파일만 고르게 한다. 클라우드 파일은 고르는 순간 인터넷에서 내려온다. */
private class PickLocalFiles : OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

/** 되돌릴 수 없어 한 번 더 묻는 일. */
private enum class Question { DELETE, DISCARD }

/** @param onDownload 받을 모델을 정했다. 어느 연결로 받을지는 앱 전체의 안내가 묻는다. */
@Composable
fun ModelsRoute(onClose: () -> Unit, onDownload: (Set<ModelId>) -> Unit, viewModel: ModelsViewModel = hiltViewModel()) {
    val models by viewModel.models.collectAsStateWithLifecycle()
    val reach by viewModel.reach.collectAsStateWithLifecycle()
    val freeBytes by viewModel.freeBytes.collectAsStateWithLifecycle()
    val unknownFiles by viewModel.unknownFiles.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(PickLocalFiles()) { uris -> viewModel.install(uris.map { it.toString() }) }
    // 확장자를 모르는 파일 앱이 많아 종류로 거르지 않는다. 맞는 파일인지는 크기와 해시로 안다.
    val pickFiles = { picker.launch(arrayOf("*/*")) }
    var asked by rememberSaveable { mutableStateOf<Pair<Question, ModelId>?>(null) }

    val onAction: (ModelId, ModelAction) -> Unit = { id, action ->
        when (action) {
            ModelAction.DOWNLOAD, ModelAction.RESUME, ModelAction.RETRY, ModelAction.REPAIR, ModelAction.UPDATE,
            ModelAction.CHANGE_NETWORK,
            -> onDownload(setOf(id))
            ModelAction.PICK_FILE -> pickFiles()
            ModelAction.PAUSE -> viewModel.pause(id)
            ModelAction.CHECK -> viewModel.check(id)
            ModelAction.DISCARD -> asked = Question.DISCARD to id
            ModelAction.DELETE -> asked = Question.DELETE to id
        }
    }

    val title = stringResource(R.string.models_title)
    SettingsPage(
        title, onClose,
        actions = {
            // 내려받는 판에서 파일로 설치할 일은 드물다. 파일로만 설치하는 판에서는 모델마다 단추가 있다.
            if (viewModel.canDownload && viewModel.canTranscribe) {
                MoreMenu(title, listOf(MenuAction(UiR.drawable.ic_folder, stringResource(R.string.models_pick_file), pickFiles)))
            }
        },
    ) {
        val all = models ?: return@SettingsPage
        if (!viewModel.canTranscribe) RecordOnlyPanel()
        ModelTask.entries.forEach { ModelSection(it, all, reach, viewModel.canDownload, onAction) }
        if (viewModel.canTranscribe) {
            SectionTitle(stringResource(R.string.models_section_install))
            Note(stringResource(if (viewModel.canDownload) R.string.models_note_online else R.string.models_note_offline))
            freeBytes?.let { Note(stringResource(R.string.models_free, LocalResources.current.sizeText(it))) }
        }
        SectionTitle(stringResource(R.string.models_section_license))
        ModelLicenses(all.map(ModelStatus::spec))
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
    task: ModelTask,
    models: List<ModelStatus>,
    reach: Reach?,
    canDownload: Boolean,
    onAction: (ModelId, ModelAction) -> Unit,
) {
    // 쓰지 않는 모델은 전에 설치한 것이 남아 있어 지울 일이 있을 때만 보인다.
    val rows = models.filter { it.spec.id.task == task && (it.spec.isUsable || it.installed != null || it.activity != null) }
        .sortedByDescending { it.spec.isUsable }
    // 이 휴대폰에서 돌지 않는 모델은 목록에 없다.
    if (rows.isEmpty()) return
    SectionTitle(stringResource(task.title))
    Panel {
        rows.forEachIndexed { index, status ->
            if (index > 0) PanelDivider()
            ModelRow(status, reach, status.actions(canDownload), onAction = { onAction(status.spec.id, it) })
        }
    }
    if (task == ModelTask.NPU_ENCODER) {
        Note(stringResource(if (rows.all { it.spec.isMeasured }) R.string.models_note_npu_encoder else R.string.models_note_npu_unmeasured))
    }
}
