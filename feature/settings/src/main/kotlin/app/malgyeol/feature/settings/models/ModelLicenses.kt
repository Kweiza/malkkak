package app.malgyeol.feature.settings.models

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.malgyeol.core.modelmanager.catalog.ModelSpec
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.core.ui.LinkRow
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.PanelDivider
import app.malgyeol.feature.settings.R
import app.malgyeol.feature.settings.licenses.License
import app.malgyeol.feature.settings.licenses.LicenseSheet

/** 모델의 출처, 고친 점, 라이선스 전문. */
private enum class ModelNotice(
    val task: ModelTask,
    @param:StringRes val title: Int,
    @param:StringRes val source: Int,
    val license: License,
    /** 우리가 고쳐 만든 모델의 원본. 고친 것을 받는 저장소가 앱에 없어 원본의 자리와 revision 을 밝힌다. */
    val madeFrom: String? = null,
) {
    COHERE(ModelTask.TRANSCRIPTION, R.string.models_notice_cohere, R.string.models_notice_cohere_source, License.APACHE_2_0),
    COHERE_NPU(
        ModelTask.NPU_ENCODER, R.string.models_name_npu_encoder, R.string.models_notice_npu_encoder_source, License.APACHE_2_0,
        madeFrom = "CohereLabs/cohere-transcribe-2.0",
    ),
    NVIDIA(ModelTask.DIARIZATION, R.string.models_notice_nvidia, R.string.models_notice_nvidia_source, License.OPENMDW_1_1),
}

@Composable
internal fun ModelLicenses(models: List<ModelSpec>) {
    var opened by rememberSaveable { mutableStateOf<ModelNotice?>(null) }
    // 이 휴대폰에서 돌지 않는 모델은 목록에 없다.
    val origins = ModelNotice.entries.mapNotNull { notice -> models.firstOrNull { it.id.task == notice.task }?.let { notice to it } }.toMap()
    Panel {
        origins.entries.forEachIndexed { index, (notice, origin) ->
            if (index > 0) PanelDivider()
            LinkRow(stringResource(notice.title), origin.license) { opened = notice }
        }
    }
    opened?.let { notice ->
        val origin = origins.getValue(notice)
        val repository = notice.madeFrom ?: checkNotNull(origin.repository)
        LicenseSheet(
            stringResource(notice.title), stringResource(notice.source, repository, origin.revision), notice.license,
            copyright = null, onDismiss = { opened = null },
        )
    }
}
