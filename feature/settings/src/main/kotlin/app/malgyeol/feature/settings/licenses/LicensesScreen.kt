package app.malgyeol.feature.settings.licenses

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.modelmanager.ModelManager
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.ui.LinkRow
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.PanelDivider
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.panel
import app.malgyeol.core.ui.panelSliceShape
import app.malgyeol.feature.settings.R
import app.malgyeol.feature.settings.SettingsFrame
import app.malgyeol.feature.settings.models.ModelLicenses
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

@HiltViewModel
internal class LicensesViewModel @Inject constructor(
    @ApplicationContext context: Context,
    manager: ModelManager,
    @IoDispatcher io: CoroutineDispatcher,
) : ViewModel() {
    val models: StateFlow<List<ModelStatus>?> = manager.statuses
    val libraries: StateFlow<List<Notice>> = flow { emit(context.libraryNotices()) }.flowOn(io)
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
}

/** 앱에 든 남의 것과 그 라이선스 전문. */
@Composable
fun LicensesRoute(onClose: () -> Unit) {
    val viewModel = hiltViewModel<LicensesViewModel>()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val libraries by viewModel.libraries.collectAsStateWithLifecycle()
    var opened by remember { mutableStateOf<Notice?>(null) }
    val open = { it: Notice -> opened = it }
    SettingsFrame(stringResource(R.string.licenses_title), onClose) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets).padding(horizontal = ScreenPadding)) {
            item {
                SectionTitle(stringResource(R.string.licenses_section_models))
                models?.let { ModelLicenses(it.map(ModelStatus::spec)) }
            }
            notices(R.string.licenses_section_engine, ENGINE_NOTICES, open)
            notices(R.string.licenses_section_content, CONTENT_NOTICES, open)
            notices(R.string.licenses_section_libraries, libraries, open)
            item { Note(stringResource(R.string.licenses_note)) }
        }
    }
    opened?.let { LicenseSheet(it.name, it.source, it.license, it.copyright) { opened = null } }
}

/** 라이브러리가 백 개가 넘어 보이는 줄만 그린다. */
private fun LazyListScope.notices(title: Int, notices: List<Notice>, onOpen: (Notice) -> Unit) {
    item { SectionTitle(stringResource(title)) }
    itemsIndexed(notices) { index, notice ->
        Surface(
            shape = panelSliceShape(isFirst = index == 0, isLast = index == notices.lastIndex),
            color = MaterialTheme.colorScheme.panel,
        ) {
            Column {
                if (index > 0) PanelDivider()
                LinkRow(notice.name, "${notice.source.lineSequence().first()}\n${notice.license.title}") { onOpen(notice) }
            }
        }
    }
}
