package app.malgyeol.feature.settings.models

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.common.EngineSupport
import app.malgyeol.core.modelmanager.ModelDownloads
import app.malgyeol.core.modelmanager.ModelSettings
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.core.ui.AppDialog
import app.malgyeol.core.ui.DialogAction
import app.malgyeol.core.ui.DialogText
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.feature.settings.AppEdition
import app.malgyeol.feature.settings.R
import app.malgyeol.core.ui.R as UiR
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 파일로만 설치하는 판의 첫 실행 안내를 보일 때인가. 쓸 수 있는 전사 모델이 없고, 아직 안내를 닫지 않았을 때만이다.
 * 이미 설치하고 있거나 하다 멈췄으면 사용자가 아는 일이라 묻지 않는다.
 */
internal fun needsGuide(isSeen: Boolean, models: List<ModelStatus>?): Boolean =
    !isSeen && models != null &&
        models.filter { it.spec.id.task == ModelTask.TRANSCRIPTION && it.spec.isUsable }
            .all { it.installed == null && it.activity == null }

/** 처음 열었을 때 한 번 하는 말. */
enum class ModelGuide {
    /** 전사를 못 하는 휴대폰이다. 모델을 받으라고 하지 않는다. */
    RECORD_ONLY,

    /** 모델 파일을 옮겨 설치해야 한다. 내려받는 판에서는 [ModelDownloadViewModel] 이 안내한다. */
    PICK_FILES,
}

@HiltViewModel
class ModelGuideViewModel @Inject constructor(
    downloads: ModelDownloads,
    private val settings: ModelSettings,
    edition: AppEdition,
    engines: EngineSupport,
) : ViewModel() {
    /** 닫았다고 적지 못해도 창은 닫는다. 다시 켜면 한 번 더 뜬다. */
    private val isClosed = MutableStateFlow(false)

    /** 할 말이 없으면 null. */
    val guide: StateFlow<ModelGuide?> = when {
        !engines.canTranscribe() -> combine(settings.isRecordOnlySeen, isClosed) { isSeen, isClosed ->
            ModelGuide.RECORD_ONLY.takeUnless { isSeen || isClosed }
        }
        edition.canUseNetwork -> flowOf(null)
        else -> combine(settings.isGuideSeen, isClosed, downloads.statuses) { isSeen, isClosed, models ->
            ModelGuide.PICK_FILES.takeIf { needsGuide(isSeen || isClosed, models) }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun close() {
        val closed = guide.value
        isClosed.value = true
        viewModelScope.launch {
            when (closed) {
                ModelGuide.RECORD_ONLY -> settings.markRecordOnlySeen()
                ModelGuide.PICK_FILES -> settings.markGuideSeen()
                null -> Unit
            }
        }
    }
}

/** 처음 열었을 때 한 번, 녹음은 바로 되고 전사에는 무엇이 필요한지, 또는 전사는 되지 않는다고 알린다. */
@Composable
fun ModelGuideHost(onOpenModels: () -> Unit, viewModel: ModelGuideViewModel = hiltViewModel()) {
    val guide by viewModel.guide.collectAsStateWithLifecycle()
    when (guide) {
        null -> Unit
        ModelGuide.RECORD_ONLY -> NoticeDialog(
            stringResource(UiR.string.ui_record_only_title), stringResource(UiR.string.ui_record_only_body), viewModel::close,
        )
        ModelGuide.PICK_FILES -> AppDialog(
            stringResource(R.string.models_guide_title), onDismiss = viewModel::close,
            confirm = DialogAction(stringResource(R.string.models_guide_open)) { viewModel.close(); onOpenModels() },
            dismiss = DialogAction(stringResource(R.string.models_guide_later), onClick = viewModel::close),
        ) {
            DialogText(stringResource(R.string.models_guide_offline))
        }
    }
}
