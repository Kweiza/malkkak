package app.malgyeol

import app.cash.turbine.test
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.NpuCheck
import app.malgyeol.core.inference.NpuChecks
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.modelmanager.InstalledModel
import app.malgyeol.core.modelmanager.InstalledModels
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelTask
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** 이 휴대폰의 NPU 가 틀린 답을 내면 NPU 모델만 없는 것이 되는지. */
class InstalledVerifiedModelsTest {
    private val check = MutableStateFlow<NpuCheck?>(null)
    private val models = InstalledVerifiedModels(
        object : InstalledModels {
            override fun available(task: ModelTask) = flowOf(ModelId.entries.filter { it.task == task }.map(::installed))
            override suspend fun find(id: ModelId) = installed(id)
            override fun verify(id: ModelId) = error("부르지 않는다")
        },
        object : NpuChecks {
            override val latest = check
            override fun observe(model: VerifiedModel) = check
        },
    )

    /** 확인을 거치지 않고는 만들 수 없게 닫아 둔 것이라 시험에서만 억지로 연다. */
    private fun installed(id: ModelId) = InstalledModel::class.java.declaredConstructors.single { it.parameterCount == 6 }
        .newInstance(id, "r1", "w8", "aaa", 1L, File("/없는/파일")) as InstalledModel

    private fun find(role: ModelRole) = runBlocking { models.find(role) }

    @Test
    fun `확인하지 않았거나 맞았으면 쓰고, 틀렸으면 NPU 모델만 없는 것으로 한다`() {
        assertThat(find(ModelRole.NPU_ENCODER)).isNotNull()
        check.value = NpuCheck(true, "맞다")
        assertThat(find(ModelRole.NPU_ENCODER)).isNotNull()
        check.value = NpuCheck(false, "틀리다")
        assertThat(find(ModelRole.NPU_ENCODER)).isNull()
        assertThat(find(ModelRole.TRANSCRIPTION)).isNotNull()
        assertThat(find(ModelRole.DIARIZATION)).isNotNull()
    }

    @Test
    fun `지켜보는 쪽은 쓸 수 있는지가 달라질 때만 안다`() = runBlocking<Unit> {
        models.observe(ModelRole.NPU_ENCODER).test {
            assertThat(awaitItem()).isNotNull()
            check.value = NpuCheck(true, "맞다")
            check.value = NpuCheck(false, "틀리다")
            assertThat(awaitItem()).isNull()
            check.value = null
            assertThat(awaitItem()).isNotNull()
        }
    }
}
