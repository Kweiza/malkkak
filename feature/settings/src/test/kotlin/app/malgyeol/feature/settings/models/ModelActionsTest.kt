package app.malgyeol.feature.settings.models

import app.malgyeol.core.modelmanager.InstallActivity
import app.malgyeol.core.modelmanager.InstallProblem
import app.malgyeol.core.modelmanager.InstallProblem.Kind
import app.malgyeol.core.modelmanager.InstallRequest
import app.malgyeol.core.modelmanager.catalog.ModelId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ModelActionsTest {
    private fun stopped(kind: Kind?) = status(InstallActivity.Stopped(1, 2, kind?.let { InstallProblem(it) }))

    @Test
    fun `인터넷 권한이 없는 판은 어느 상태에서도 내려받기를 권하지 않는다`() {
        val downloads = setOf(ModelAction.DOWNLOAD, ModelAction.RESUME, ModelAction.RETRY, ModelAction.REPAIR, ModelAction.UPDATE)
        val states = listOf(status(null)) + (Kind.entries + null).map(::stopped)
        for (state in states) {
            assertThat(state.actions(canUseNetwork = false).intersect(downloads)).isEmpty()
            assertThat(state.actions(canUseNetwork = false).first()).isEqualTo(ModelAction.PICK_FILE)
            // 내려받는 판에서는 파일로 넣으라고 하지 않는다. 그 길은 화면의 점 세 개 안에 있다.
            assertThat(state.actions(canUseNetwork = true).first()).isIn(downloads)
            assertThat(state.actions(canUseNetwork = true)).doesNotContain(ModelAction.PICK_FILE)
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
    fun `내려받는 동안에는 연결을 바꾸거나 멈추고, 확인하는 동안에는 아무것도 없다`() {
        assertThat(receiving(ModelId.ASR_Q8, 1, wifiOnly = true).actions(true))
            .containsExactly(ModelAction.CHANGE_NETWORK, ModelAction.PAUSE).inOrder()
        // 파일에서 옮기는 데는 연결을 쓰지 않는다.
        val fromFile = InstallRequest.LocalFile(ModelId.ASR_Q8, "content://1")
        assertThat(status(InstallActivity.Receiving(1, 2, 0), request = fromFile).actions(true)).containsExactly(ModelAction.PAUSE)
        assertThat(status(InstallActivity.Receiving(1, 2, 0)).actions(true)).containsExactly(ModelAction.PAUSE)
        assertThat(status(InstallActivity.Waiting(1, 2)).actions(true)).containsExactly(ModelAction.PAUSE)
        assertThat(status(InstallActivity.Verifying(1, 2)).actions(true)).isEmpty()
    }

    @Test
    fun `파일로 설치하는 판의 첫 안내는 전사 모델이 없을 때 한 번만 보인다`() {
        val none = ModelId.entries.map { status(null, it) }
        assertThat(needsGuide(isSeen = false, none)).isTrue()
        assertThat(needsGuide(isSeen = true, none)).isFalse()
        assertThat(needsGuide(isSeen = false, models = null)).isFalse()
        val receiving = none.map { if (it.spec.id == ModelId.ASR_Q8) it.copy(activity = InstallActivity.Waiting(0, 1)) else it }
        assertThat(needsGuide(isSeen = false, receiving)).isFalse()
        // 쓰지 않는 모델을 받다 만 것은 모델이 있는 것이 아니다.
        val useless = none.map { if (it.spec.id == ModelId.ASR_F16) it.copy(activity = InstallActivity.Stopped(1, 2, null)) else it }
        assertThat(needsGuide(isSeen = false, useless)).isTrue()
    }

    @Test
    fun `받을 자리가 없는 모델은 내려받는 판에서도 파일로만 설치한다`() {
        val npu = ModelId.NPU_ENCODER
        for (canUseNetwork in listOf(true, false)) {
            assertThat(absent(npu).actions(canUseNetwork)).containsExactly(ModelAction.PICK_FILE)
            for (kind in Kind.entries) {
                val broken = status(InstallActivity.Stopped(1, 2, InstallProblem(kind)), npu)
                assertThat(broken.actions(canUseNetwork)).containsExactly(ModelAction.PICK_FILE, ModelAction.DISCARD).inOrder()
            }
            assertThat(installed(npu, sha256 = "옛 판").actions(canUseNetwork)).containsExactly(ModelAction.PICK_FILE, ModelAction.DELETE).inOrder()
            assertThat(installed(npu).actions(canUseNetwork)).containsExactly(ModelAction.CHECK, ModelAction.DELETE).inOrder()
        }
    }

    @Test
    fun `쓰지 않는 모델은 설치를 권하지 않고 남은 것을 지울 길만 준다`() {
        assertThat(status(null, ModelId.ASR_F16).actions(true)).isEmpty()
        assertThat(status(InstallActivity.Stopped(1, 2, null), ModelId.ASR_F16).actions(true)).containsExactly(ModelAction.DISCARD)
    }
}
