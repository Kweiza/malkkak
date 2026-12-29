package app.malgyeol.feature.settings.models

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.modelmanager.ModelDownloads
import app.malgyeol.core.modelmanager.ModelSettings
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.core.ui.AppDialog
import app.malgyeol.core.ui.DialogAction
import app.malgyeol.core.ui.DialogText
import app.malgyeol.feature.settings.AppEdition
import app.malgyeol.feature.settings.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 파일로만 설치하는 판의 첫 실행 안내를 보일 때인가. 쓸 수 있는 전사 모델이 없고, 아직 안내를 닫지 않았을 때만이다.
 * 이미 설치하고 있거나 하다 멈췄으면 사용자가 아는 일이라 묻지 않는다. 내려받는 판은 [ModelDownloadViewModel] 이 안내한다.
 */
internal fun needsGuide(isSeen: Boolean, models: List<ModelStatus>?): Boolean =
    !isSeen && models != null &&
        models.filter { it.spec.id.task == ModelTask.TRANSCRIPTION && it.spec.id.isUsable }
            .all { it.installed == null && it.activity == null }

@HiltViewModel
class ModelGuideViewModel @Inject constructor(
    downloads: ModelDownloads,
    private val settings: ModelSettings,
    edition: AppEdition,
) : ViewModel() {
    /** 닫았다고 적지 못해도 창은 닫는다. 다시 켜면 한 번 더 뜬다. */
    private val isClosed = MutableStateFlow(false)

    val isNeeded: StateFlow<Boolean> = combine(settings.isGuideSeen, isClosed, downloads.statuses) { isSeen, isClosed, models ->
        !edition.canUseNetwork && needsGuide(isSeen || isClosed, models)
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun close() {
        isClosed.value = true
        viewModelScope.launch { settings.markGuideSeen() }
    }
}

/** 처음 열었을 때 한 번, 녹음은 바로 되고 전사에는 모델 파일이 필요하다고 알린다. */
@Composable
fun ModelGuideHost(onOpenModels: () -> Unit, viewModel: ModelGuideViewModel = hiltViewModel()) {
    val isNeeded by viewModel.isNeeded.collectAsStateWithLifecycle()
    if (!isNeeded) return
    AppDialog(
        stringResource(R.string.models_guide_title), onDismiss = viewModel::close,
        confirm = DialogAction(stringResource(R.string.models_guide_open)) { viewModel.close(); onOpenModels() },
        dismiss = DialogAction(stringResource(R.string.models_guide_later), onClick = viewModel::close),
    ) {
        DialogText(stringResource(R.string.models_guide_offline))
    }
}
