package app.malgyeol.feature.settings.models

import app.malgyeol.core.common.Edits
import app.malgyeol.core.modelmanager.ModelDownloads
import app.malgyeol.core.modelmanager.ModelSettings
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.feature.settings.AppEdition
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModelGuideViewModelTest {
    private object NoModel : ModelDownloads {
        override val statuses = MutableStateFlow<List<ModelStatus>?>(listOf(absent(ModelId.ASR_Q8)))
        override fun download(id: ModelId, wifiOnly: Boolean) = error("부르지 않는다")
        override fun pause(id: ModelId) = error("부르지 않는다")
        override suspend fun availableSpace() = 0L
        override suspend fun shortageFor(ids: Collection<ModelId>) = 0L
    }

    /** 저장공간이 꽉 차 아무것도 적지 못한다. */
    private object FullDisk : Edits {
        override fun launch(edit: suspend () -> Unit) = Unit
        override suspend fun <T : Any> run(edit: suspend () -> T): T? = null
        override suspend fun <T : Any> quietly(edit: suspend () -> T): T? = null
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `닫았다고 적지 못해도 닫힌다`() = runBlocking<Unit> {
        val viewModel = ModelGuideViewModel(NoModel, ModelSettings(RuntimeEnvironment.getApplication(), FullDisk), AppEdition("1", canUseNetwork = false))
        withTimeout(10_000) { viewModel.isNeeded.first { it } }
        viewModel.close()
        withTimeout(10_000) { viewModel.isNeeded.first { !it } }
        assertThat(viewModel.isNeeded.value).isFalse()
    }
}
