package app.malgyeol.feature.settings.models

import app.malgyeol.core.inference.EngineAvailability
import app.malgyeol.core.modelmanager.InstallActivity
import app.malgyeol.core.modelmanager.InstallProblem
import app.malgyeol.core.modelmanager.InstallProblem.Kind
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelCatalog
import app.malgyeol.core.modelmanager.catalog.ModelId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ModelActionsTest {
    private val catalog = ModelCatalog.bundled()

    private fun status(activity: InstallActivity?, id: ModelId = ModelId.ASR_Q8) =
        ModelStatus(catalog.find(id), installed = null, activity)

    private fun stopped(kind: Kind?) = status(InstallActivity.Stopped(1, 2, kind?.let { InstallProblem(it) }))

    @Test
    fun `인터넷 권한이 없는 판은 어느 상태에서도 내려받기를 권하지 않는다`() {
        val downloads = setOf(ModelAction.DOWNLOAD, ModelAction.RESUME, ModelAction.RETRY, ModelAction.REPAIR, ModelAction.UPDATE)
        val states = listOf(status(null)) + (Kind.entries + null).map(::stopped)
        for (state in states) {
            assertThat(state.actions(canDownload = false).intersect(downloads)).isEmpty()
            assertThat(state.actions(canDownload = false).first()).isEqualTo(ModelAction.PICK_FILE)
            assertThat(state.actions(canDownload = true).first()).isIn(downloads)
        }
    }

    @Test
    fun `멈춘 까닭에 맞는 일을 권한다`() {
        assertThat(stopped(null).actions(true).first()).isEqualTo(ModelAction.RESUME)
        assertThat(stopped(Kind.DAMAGED).actions(true).first()).isEqualTo(ModelAction.REPAIR)
        assertThat(stopped(Kind.NO_SPACE).actions(true).first()).isEqualTo(ModelAction.RETRY)
        assertThat(stopped(Kind.NO_SPACE).actions(true)).contains(ModelAction.DISCARD)
    }

    @Test
    fun `받는 동안에는 멈추기만, 확인하는 동안에는 아무것도 없다`() {
        assertThat(status(InstallActivity.Receiving(1, 2, 0)).actions(true)).containsExactly(ModelAction.PAUSE)
        assertThat(status(InstallActivity.Waiting(1, 2)).actions(true)).containsExactly(ModelAction.PAUSE)
        assertThat(status(InstallActivity.Verifying(1, 2)).actions(true)).isEmpty()
    }

    @Test
    fun `첫 안내는 전사할 수 있는 앱에 전사 모델이 없을 때 한 번만 보인다`() {
        val none = ModelId.entries.map { status(null, it) }
        val missing = EngineAvailability.ModelMissing
        assertThat(needsGuide(isSeen = false, missing, none)).isTrue()
        assertThat(needsGuide(isSeen = true, missing, none)).isFalse()
        assertThat(needsGuide(isSeen = false, EngineAvailability.NotIncluded, none)).isFalse()
        assertThat(needsGuide(isSeen = false, missing, models = null)).isFalse()
        val receiving = none.map { if (it.spec.id == ModelId.ASR_F16) it.copy(activity = InstallActivity.Waiting(0, 1)) else it }
        assertThat(needsGuide(isSeen = false, missing, receiving)).isFalse()
    }
}
