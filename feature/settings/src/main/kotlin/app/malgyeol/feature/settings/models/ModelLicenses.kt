package app.malgyeol.feature.settings.models

import androidx.annotation.RawRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import app.malgyeol.core.modelmanager.catalog.ModelSpec
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.feature.settings.R

/** 모델의 출처, 고친 점, 라이선스 전문. 인터넷이 없는 판에서도 볼 수 있게 전문을 앱에 담는다. */
private enum class ModelNotice(
    val task: ModelTask,
    @param:StringRes val title: Int,
    @param:StringRes val source: Int,
    @param:RawRes val license: Int,
) {
    COHERE(ModelTask.TRANSCRIPTION, R.string.models_notice_cohere, R.string.models_notice_cohere_source, R.raw.license_apache_2_0),
    NVIDIA(ModelTask.DIARIZATION, R.string.models_notice_nvidia, R.string.models_notice_nvidia_source, R.raw.license_openmdw_1_1),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelLicenses(models: List<ModelSpec>) {
    var opened by rememberSaveable { mutableStateOf<ModelNotice?>(null) }
    Panel {
        ModelNotice.entries.forEachIndexed { index, notice ->
            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.outlineVariant)
            TitleAndDescription(
                stringResource(notice.title), models.first { it.id.task == notice.task }.license,
                Modifier.fillMaxWidth().clickable(role = Role.Button) { opened = notice }.padding(20.dp),
            )
        }
    }
    opened?.let { notice ->
        ModalBottomSheet({ opened = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
                    val origin = models.first { it.id.task == notice.task }
                    Text(stringResource(notice.title), style = MaterialTheme.typography.titleLarge)
                    Text(
                        stringResource(notice.source, origin.repository, origin.revision),
                        Modifier.padding(vertical = 16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(licenseText(notice.license), style = MaterialTheme.typography.bodySmall.copy(localeList = LocaleList("en")))
                }
            }
        }
    }
}

/** 원문은 80칸에서 줄을 바꾼다. 좁은 화면에서 들쭉날쭉하지 않게 문단으로 잇는다. */
@Composable
private fun licenseText(@RawRes license: Int): String {
    val resources = LocalResources.current
    return remember(license) {
        resources.openRawResource(license).use { it.readBytes().decodeToString() }
            .trim().split(Regex("""\n\s*\n""")).joinToString("\n\n") { it.trim().replace(Regex("""\s*\n\s*"""), " ") }
    }
}
