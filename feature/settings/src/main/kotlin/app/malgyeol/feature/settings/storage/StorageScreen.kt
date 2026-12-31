package app.malgyeol.feature.settings.storage

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.database.Trash
import app.malgyeol.core.ui.DestructiveDialog
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.PanelDivider
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.sizeText
import app.malgyeol.core.ui.tabular
import app.malgyeol.feature.settings.R
import app.malgyeol.feature.settings.SettingsPage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
internal class StorageViewModel @Inject constructor(private val survey: StorageSurvey) : ViewModel() {
    /** 재기 전이면 null. 모델을 지우고 돌아온 때처럼 화면이 다시 보일 때마다 새로 잰다. */
    val use: StateFlow<StorageUse?> = survey.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    fun deleteOriginals() {
        viewModelScope.launch { survey.deleteOriginals() }
    }
}

@Composable
fun StorageRoute(onClose: () -> Unit, onOpenModels: () -> Unit, onOpenTrash: () -> Unit) {
    val viewModel = hiltViewModel<StorageViewModel>()
    val use by viewModel.use.collectAsStateWithLifecycle()
    var isAsking by rememberSaveable { mutableStateOf(false) }
    SettingsPage(stringResource(R.string.storage_title), onClose) {
        val shown = use ?: return@SettingsPage
        SectionTitle(stringResource(R.string.storage_section_kept))
        Panel {
            AmountRow(
                stringResource(R.string.storage_recordings), stringResource(R.string.storage_count, shown.recordings.count),
                shown.recordings.bytes,
            )
            PanelDivider()
            AmountRow(
                stringResource(R.string.storage_originals), stringResource(R.string.storage_originals_body, shown.originals.count),
                shown.originals.bytes,
            )
            if (shown.originals.count > 0) {
                TextButton({ isAsking = true }, Modifier.padding(start = 8.dp, bottom = 8.dp)) {
                    Text(stringResource(R.string.storage_originals_delete))
                }
            }
            PanelDivider()
            AmountRow(
                stringResource(R.string.storage_trash), stringResource(R.string.storage_trash_body, shown.trash.count, Trash.KEPT_DAYS),
                shown.trash.bytes, onOpenTrash,
            )
            PanelDivider()
            AmountRow(stringResource(R.string.storage_texts), stringResource(R.string.storage_texts_body), shown.texts)
        }
        Note(stringResource(R.string.storage_recordings_note))
        SectionTitle(stringResource(R.string.storage_section_other))
        Panel {
            AmountRow(stringResource(R.string.storage_models), stringResource(R.string.storage_models_body), shown.models, onOpenModels)
            PanelDivider()
            AmountRow(stringResource(R.string.storage_temporary), stringResource(R.string.storage_temporary_body), shown.temporary)
        }
        Note(stringResource(R.string.models_free, LocalResources.current.sizeText(shown.free)))
    }
    if (isAsking) {
        DestructiveDialog(
            stringResource(R.string.storage_originals_ask_title), stringResource(R.string.storage_originals_ask_body),
            stringResource(R.string.storage_originals_delete), viewModel::deleteOriginals,
        ) { isAsking = false }
    }
}

/** @param onClick 줄일 수 있는 화면이 따로 있으면 그리로 간다. */
@Composable
private fun AmountRow(title: String, description: String, bytes: Long, onClick: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 72.dp)
            .padding(horizontal = PanelPadding, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TitleAndDescription(title, description, Modifier.weight(1f).padding(end = 16.dp))
        Text(LocalResources.current.sizeText(bytes), style = MaterialTheme.typography.titleMedium.tabular)
    }
}
