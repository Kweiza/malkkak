package app.malgyeol.feature.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.export.ExportFormat
import app.malgyeol.core.export.ExportOptions
import app.malgyeol.core.export.TextVersion
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.SwitchRow
import app.malgyeol.core.ui.TitleAndDescription

/** 저장할 자리를 고르는 시스템 화면. 종류가 그때그때 달라 기본 제공 계약을 쓰지 못한다. */
private object PickSaveTarget : ActivityResultContract<ExportPayload, Uri?>() {
    override fun createIntent(context: Context, input: ExportPayload): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.mimeType).putExtra(Intent.EXTRA_TITLE, input.name)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportRoute(recordingId: String, onClose: () -> Unit) {
    val viewModel = hiltViewModel<ExportViewModel, ExportViewModel.Factory>(key = recordingId) { it.create(recordingId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val choice by viewModel.choice.collectAsStateWithLifecycle()
    val options by viewModel.options.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pending by remember { mutableStateOf<ExportPayload?>(null) }
    val picker = rememberLauncherForActivityResult(PickSaveTarget) { target ->
        if (target != null) viewModel.save(pending, target)
        pending = null
    }
    // 화면을 떠나면 쓰던 것이 끊긴다. 몇 초 걸리는 일이라 끝날 때까지 붙잡는다.
    val isWorking = progress == ExportProgress.WORKING
    BackHandler(isWorking) {}

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.export_title)) }, navigationIcon = { BackButton({ if (!isWorking) onClose() }) })
        },
        bottomBar = {
            ExportBar(
                isEnabled = state?.canExport(choice) == true && !isWorking,
                isWorking = isWorking,
                onSave = { viewModel.payload()?.let { pending = it; picker.launch(it) } },
                onShare = { viewModel.payload()?.let { viewModel.share(it, context::startActivity) } },
            )
        },
    ) { insets ->
        val shown = state ?: return@Scaffold
        Column(
            Modifier
                .fillMaxSize()
                .padding(insets)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenPadding)
                .padding(bottom = 24.dp),
        ) {
            Choices(shown, choice, viewModel::choose)
            if (!shown.hasText) Note(stringResource(R.string.export_no_text))
            (choice as? ExportChoice.Text)?.let { Options(shown, it.format, options, viewModel::change) }
        }
    }

    when (progress) {
        ExportProgress.SAVED -> NoticeDialog(
            stringResource(R.string.export_saved_title), stringResource(R.string.export_saved_body), viewModel::acknowledge,
        )
        ExportProgress.FAILED -> NoticeDialog(
            stringResource(R.string.export_failed_title), stringResource(R.string.export_failed_body), viewModel::acknowledge,
        )
        ExportProgress.IDLE, ExportProgress.WORKING -> Unit
    }
}

private fun ExportState.canExport(choice: ExportChoice): Boolean = when (choice) {
    ExportChoice.Audio -> audio != null
    is ExportChoice.Text -> hasText
}

@Composable
private fun Choices(state: ExportState, selected: ExportChoice, onSelect: (ExportChoice) -> Unit) {
    SectionTitle(stringResource(R.string.export_section_what))
    Panel(Modifier.selectableGroup()) {
        ChoiceRow(
            stringResource(R.string.export_audio), state.audio.description(),
            isSelected = selected == ExportChoice.Audio, isEnabled = state.audio != null,
        ) { onSelect(ExportChoice.Audio) }
        ExportChoice.texts.forEach { choice ->
            val (title, description) = choice.format.texts()
            ChoiceRow(
                stringResource(title), stringResource(description),
                isSelected = selected == choice, isEnabled = state.hasText,
            ) { onSelect(choice) }
        }
    }
}

@Composable
private fun AudioToExport?.description(): String {
    if (this == null) return stringResource(R.string.export_audio_missing)
    val size = Formatter.formatShortFileSize(LocalContext.current, bytes)
    return stringResource(
        if (isImported) R.string.export_audio_imported else R.string.export_audio_recorded, extension.uppercase(), size,
    )
}

private fun ExportFormat.texts(): Pair<Int, Int> = when (this) {
    ExportFormat.TXT -> R.string.export_txt to R.string.export_txt_body
    ExportFormat.SRT -> R.string.export_srt to R.string.export_srt_body
    ExportFormat.VTT -> R.string.export_vtt to R.string.export_vtt_body
    ExportFormat.MARKDOWN -> R.string.export_md to R.string.export_md_body
    ExportFormat.JSON -> R.string.export_json to R.string.export_json_body
}

@Composable
private fun ChoiceRow(title: String, description: String, isSelected: Boolean, isEnabled: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(isSelected, enabled = isEnabled, role = Role.RadioButton, onClick = onSelect)
            .alpha(if (isEnabled) 1f else DISABLED_ALPHA)
            .heightIn(min = 64.dp)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RadioButton(isSelected, onClick = null, enabled = isEnabled)
        TitleAndDescription(title, description, Modifier.weight(1f))
    }
}

/** 이 녹음과 이 형식에서 뜻이 있는 것만 보인다. */
@Composable
private fun Options(
    state: ExportState,
    format: ExportFormat,
    options: ExportOptions,
    onChange: ((ExportOptions) -> ExportOptions) -> Unit,
) {
    if (!state.hasSpeakers && !state.hasEdits && format.isSubtitle) return
    @Composable
    fun row(@StringRes title: Int, @StringRes body: Int, isOn: Boolean, change: (ExportOptions, Boolean) -> ExportOptions) =
        SwitchRow(stringResource(title), stringResource(body), isOn) { isNowOn -> onChange { change(it, isNowOn) } }

    SectionTitle(stringResource(R.string.export_section_options))
    Panel {
        if (state.hasSpeakers) {
            row(R.string.export_option_speakers, R.string.export_option_speakers_body, options.includeSpeakers) { old, isOn ->
                old.copy(includeSpeakers = isOn)
            }
            if (options.includeSpeakers) {
                row(R.string.export_option_names, R.string.export_option_names_body, options.includeSpeakerNames) { old, isOn ->
                    old.copy(includeSpeakerNames = isOn)
                }
            }
        }
        if (!format.isSubtitle) {
            row(R.string.export_option_times, R.string.export_option_times_body, options.includeTimestamps) { old, isOn ->
                old.copy(includeTimestamps = isOn)
            }
        }
        if (state.hasEdits) {
            row(R.string.export_option_edited, R.string.export_option_edited_body, options.version == TextVersion.EDITED) { old, isOn ->
                old.copy(version = if (isOn) TextVersion.EDITED else TextVersion.ORIGINAL)
            }
        }
    }
}

@Composable
private fun ExportBar(isEnabled: Boolean, isWorking: Boolean, onSave: () -> Unit, onShare: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).navigationBarsPadding()) {
        if (isWorking) LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(Modifier.padding(horizontal = ScreenPadding, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val button = Modifier.weight(1f).heightIn(min = 52.dp)
            OutlinedButton(onSave, button, enabled = isEnabled) { Text(stringResource(R.string.export_save)) }
            Button(onShare, button, enabled = isEnabled) { Text(stringResource(R.string.export_share)) }
        }
    }
}

private const val DISABLED_ALPHA = 0.38f
