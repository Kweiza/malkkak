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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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

    private fun viewModel(canTranscribe: Boolean, canDownload: Boolean, edits: Edits = DirectEdits) = ModelGuideViewModel(
        NoModel, ModelSettings(RuntimeEnvironment.getApplication(), edits), AppEdition("1", canUseNetwork = canDownload), { canTranscribe },
    )

    private suspend fun StateFlow<ModelGuide?>.shown(): ModelGuide? = withTimeoutOrNull(10_000) { first { it != null } }

    /** 뜰 틈을 주고 본다. 끝내 뜨지 않는 것은 기다려야만 안다. */
    private suspend fun StateFlow<ModelGuide?>.settled(): ModelGuide? = withTimeoutOrNull(1_000) { first { it != null } }

    @Test
    fun `닫았다고 적지 못해도 닫힌다`() = runBlocking<Unit> {
        val viewModel = viewModel(canTranscribe = true, canDownload = false, FullDisk)
        assertThat(viewModel.guide.shown()).isEqualTo(ModelGuide.PICK_FILES)
        viewModel.close()
        withTimeout(10_000) { viewModel.guide.first { it == null } }
    }

    @Test
    fun `전사를 못 하는 휴대폰에는 어느 판에서나 모델을 받으라는 말 대신 녹음만 된다고 한 번 알린다`() = runBlocking<Unit> {
        val unsaved = viewModel(canTranscribe = false, canDownload = true, FullDisk)
        assertThat(unsaved.guide.shown()).isEqualTo(ModelGuide.RECORD_ONLY)
        unsaved.close()
        withTimeout(10_000) { unsaved.guide.first { it == null } }

        val saved = viewModel(canTranscribe = false, canDownload = false)
        assertThat(saved.guide.shown()).isEqualTo(ModelGuide.RECORD_ONLY)
        saved.close()
        withTimeout(10_000) { ModelSettings(RuntimeEnvironment.getApplication(), DirectEdits).isRecordOnlySeen.first { it } }
        for (canDownload in listOf(true, false)) assertThat(viewModel(canTranscribe = false, canDownload).guide.settled()).isNull()
    }
}
