package app.malgyeol.feature.export

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.export.ExportFormat
import app.malgyeol.core.export.ExportOptions
import app.malgyeol.core.export.TextVersion
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.core.ui.PageFrame
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.PanelDivider
import app.malgyeol.core.ui.ProgressLine
import app.malgyeol.core.ui.RadioRow
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.SwitchRow
import app.malgyeol.core.ui.sizeText

/** 저장할 자리를 고르는 시스템 화면. 종류가 그때그때 달라 기본 제공 계약을 쓰지 못한다. */
private object PickSaveTarget : ActivityResultContract<ExportPayload, Uri?>() {
    override fun createIntent(context: Context, input: ExportPayload): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.mimeType).putExtra(Intent.EXTRA_TITLE, input.name)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data
}

@Composable
fun ExportRoute(recordingId: String, onClose: () -> Unit) {
    val viewModel = hiltViewModel<ExportViewModel, ExportViewModel.Factory>(key = recordingId) { it.create(recordingId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val isWorking by viewModel.isWorking.collectAsStateWithLifecycle()
    val hasShareFailed by viewModel.hasShareFailed.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pending by remember { mutableStateOf<ExportPayload?>(null) }
    val picker = rememberLauncherForActivityResult(PickSaveTarget) { target ->
        if (target != null) viewModel.save(pending, target)
        pending = null
    }

    val scroll = rememberScrollState()
    PageFrame(
        stringResource(R.string.export_title), isScrolled = scroll.canScrollBackward, onClose,
        bottomBar = {
            ExportBar(
                isEnabled = state?.canExport == true && !isWorking,
                isWorking = isWorking,
                onSave = { viewModel.payload()?.let { pending = it; picker.launch(it) } },
                onShare = { viewModel.payload()?.let { viewModel.share(it, context::startActivity) } },
            )
        },
    ) { insets ->
        val shown = state ?: return@PageFrame
        Column(
            Modifier
                .fillMaxSize()
                .padding(insets)
                .verticalScroll(scroll)
                .padding(horizontal = ScreenPadding)
                .padding(bottom = 24.dp),
        ) {
            Choices(shown) { choice -> viewModel.pick { it.copy(choice = choice) } }
            if (!shown.hasText) Note(stringResource(if (shown.hasMarks) R.string.export_only_marks else R.string.export_no_text))
            (shown.choice as? ExportChoice.Text)?.let { Options(shown, it.format, viewModel::pick) }
        }
    }

    if (hasShareFailed) {
        NoticeDialog(
            stringResource(R.string.export_failed_title), stringResource(R.string.export_share_failed_body),
            viewModel::acknowledgeShareFailure,
        )
    }
}

@Composable
private fun Choices(state: ExportState, onSelect: (ExportChoice) -> Unit) {
    SectionTitle(stringResource(R.string.export_section_what))
    Panel(Modifier.selectableGroup()) {
        state.choices.forEachIndexed { i, choice ->
            if (i > 0) PanelDivider()
            val (title, description) = when (choice) {
                ExportChoice.Audio -> stringResource(R.string.export_audio) to state.source.audio.description()
                is ExportChoice.Text -> choice.format.texts().let { (title, body) -> stringResource(title) to stringResource(body) }
            }
            RadioRow(title, description, isSelected = state.choice == choice, isEnabled = state.offers(choice)) { onSelect(choice) }
        }
    }
}

@Composable
private fun AudioToExport?.description(): String {
    if (this == null) return stringResource(R.string.export_audio_missing)
    val size = LocalResources.current.sizeText(bytes)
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

/** 이 녹음과 이 형식에서 뜻이 있는 것만 보인다. */
@Composable
private fun Options(state: ExportState, format: ExportFormat, onPick: ((ExportPicks) -> ExportPicks) -> Unit) {
    val options = state.options
    val rows = buildList<OptionRow> {
        fun pick(@StringRes title: Int, @StringRes body: Int, isOn: Boolean, change: (ExportPicks, Boolean) -> ExportPicks) =
            add(OptionRow(title, body, isOn) { isNowOn -> onPick { change(it, isNowOn) } })

        fun option(@StringRes title: Int, @StringRes body: Int, isOn: Boolean, change: (ExportOptions, Boolean) -> ExportOptions) =
            pick(title, body, isOn) { old, isNowOn -> old.copy(options = change(old.options, isNowOn)) }

        if (state.hasSpeakers) {
            option(R.string.export_option_speakers, R.string.export_option_speakers_body, options.includeSpeakers) { old, isOn ->
                old.copy(includeSpeakers = isOn)
            }
            if (options.includeSpeakers) {
                option(R.string.export_option_names, R.string.export_option_names_body, options.includeSpeakerNames) { old, isOn ->
                    old.copy(includeSpeakerNames = isOn)
                }
            }
        }
        if (state.hasText && !format.isSubtitle) {
            option(R.string.export_option_times, R.string.export_option_times_body, options.includeTimestamps) { old, isOn ->
                old.copy(includeTimestamps = isOn)
            }
        }
        if (state.hasEdits) {
            pick(R.string.export_option_edited, R.string.export_option_edited_body, state.version == TextVersion.EDITED) { old, isOn ->
                old.copy(version = if (isOn) TextVersion.EDITED else TextVersion.ORIGINAL)
            }
        }
        if (state.hasMarks && !format.isSubtitle) {
            pick(R.string.export_option_marks, R.string.export_option_marks_body, options.includeMarks) { old, isOn ->
                old.copy(includeMarks = isOn)
            }
        }
    }
    if (rows.isNotEmpty()) {
        SectionTitle(stringResource(R.string.export_section_options))
        Panel {
            rows.forEachIndexed { i, row ->
                if (i > 0) PanelDivider()
                SwitchRow(stringResource(row.title), stringResource(row.body), row.isOn, row.onChange)
            }
        }
    }
    if (state.hasMarks && format.isSubtitle) Note(stringResource(R.string.export_no_marks_in_subtitles))
}

private class OptionRow(@param:StringRes val title: Int, @param:StringRes val body: Int, val isOn: Boolean, val onChange: (Boolean) -> Unit)

@Composable
private fun ExportBar(isEnabled: Boolean, isWorking: Boolean, onSave: () -> Unit, onShare: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).navigationBarsPadding()) {
        if (isWorking) ProgressLine(null)
        Row(Modifier.padding(horizontal = ScreenPadding, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val button = Modifier.weight(1f).heightIn(min = 52.dp)
            FilledTonalButton(onSave, button, enabled = isEnabled) { Text(stringResource(R.string.export_save)) }
            Button(onShare, button, enabled = isEnabled) { Text(stringResource(R.string.export_share)) }
        }
    }
}
