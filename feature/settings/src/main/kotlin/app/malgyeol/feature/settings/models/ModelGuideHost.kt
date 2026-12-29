package app.malgyeol.feature.settings.models

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.inference.EngineAvailability
import app.malgyeol.core.inference.EngineProvider
import app.malgyeol.core.inference.TranscriptionEngine
import app.malgyeol.core.modelmanager.ModelManager
import app.malgyeol.core.modelmanager.ModelSettings
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.feature.settings.AppEdition
import app.malgyeol.feature.settings.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 첫 실행 안내를 보일 때인가. 전사할 수 있는 앱인데 전사 모델이 없고, 아직 안내를 닫지 않았을 때만이다.
 * 이미 받고 있거나 받다 멈췄으면 사용자가 아는 일이라 묻지 않는다.
 */
internal fun needsGuide(isSeen: Boolean, engine: EngineAvailability, models: List<ModelStatus>?): Boolean =
    !isSeen && engine !is EngineAvailability.NotIncluded && models != null &&
        models.filter { it.spec.id.task == ModelTask.TRANSCRIPTION }.all { it.installed == null && it.activity == null }

@HiltViewModel
class ModelGuideViewModel @Inject constructor(
    manager: ModelManager,
    private val settings: ModelSettings,
    transcription: EngineProvider<@JvmSuppressWildcards TranscriptionEngine>,
    val edition: AppEdition,
) : ViewModel() {
    val isNeeded: StateFlow<Boolean> = combine(settings.isGuideSeen, transcription.availability, manager.statuses, ::needsGuide)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun close() {
        viewModelScope.launch { settings.markGuideSeen() }
    }
}

/** 처음 열었을 때 한 번, 녹음은 바로 되고 전사에는 모델이 필요하다고 알린다. */
@Composable
fun ModelGuideHost(onOpenModels: () -> Unit, viewModel: ModelGuideViewModel = hiltViewModel()) {
    val isNeeded by viewModel.isNeeded.collectAsStateWithLifecycle()
    if (!isNeeded) return
    AlertDialog(
        onDismissRequest = viewModel::close,
        title = { Text(stringResource(R.string.models_guide_title)) },
        text = {
            Text(stringResource(if (viewModel.edition.canUseNetwork) R.string.models_guide_online else R.string.models_guide_offline))
        },
        confirmButton = {
            TextButton({ viewModel.close(); onOpenModels() }) { Text(stringResource(R.string.models_guide_open)) }
        },
        dismissButton = { TextButton(viewModel::close) { Text(stringResource(R.string.models_guide_later)) } },
    )
}
