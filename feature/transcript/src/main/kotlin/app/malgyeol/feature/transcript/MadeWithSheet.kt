package app.malgyeol.feature.transcript

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.malgyeol.core.database.model.MadeWith
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.processing.devicesText
import app.malgyeol.core.ui.BottomSheet
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.SheetPadding
import app.malgyeol.core.ui.ValueRow

/** 이 글을 무엇으로 만들었나. 장치는 고른 것이 아니라 엔진이 조각마다 알린 것이다. */
@Composable
internal fun MadeWithSheet(stages: List<MadeWith>, onDismiss: () -> Unit) {
    val resources = LocalResources.current
    BottomSheet(stringResource(R.string.transcript_made_with), onDismiss) {
        for (stage in stages) {
            SectionTitle(stringResource(stage.stage.title), inset = SheetPadding)
            val devices = if (stage.millisByDevice.isEmpty()) stage.device?.name else resources.devicesText(stage.millisByDevice)
            devices?.let { Fact(R.string.transcript_made_with_device, it) }
            Fact(R.string.transcript_made_with_model, "${stage.engine.modelId} · ${stage.engine.precision}")
            stage.npuModel?.let { Fact(R.string.transcript_made_with_npu_model, it.id) }
            Fact(R.string.transcript_made_with_runtime, stage.engine.runtime)
        }
    }
}

@Composable
private fun Fact(label: Int, value: String) = ValueRow(stringResource(label), value, SheetPadding)

private val RunStage.title: Int
    get() = when (this) {
        RunStage.TRANSCRIBE -> R.string.transcript_made_with_transcription
        RunStage.DIARIZE -> R.string.transcript_made_with_diarization
    }
