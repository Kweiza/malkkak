package app.malgyeol.feature.settings.models

import app.malgyeol.core.modelmanager.InstallActivity
import app.malgyeol.core.modelmanager.InstallRequest
import app.malgyeol.core.modelmanager.ModelDownloads
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.feature.settings.AppEdition
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** 모델을 받자는 안내가 언제 뜨고, 고른 것이 어디로 가는지. */
@OptIn(ExperimentalCoroutinesApi::class)
class ModelDownloadViewModelTest {
    private val asr = ModelId.ASR_Q8
    private val speakers = ModelId.DIARIZATION

    private class FakeDownloads(vararg models: ModelStatus) : ModelDownloads {
        override val statuses = MutableStateFlow<List<ModelStatus>?>(models.toList())
        val asked = mutableListOf<InstallRequest>()
        val paused = mutableListOf<ModelId>()
        var short = 0L
        override fun download(id: ModelId, wifiOnly: Boolean) { asked += InstallRequest.Download(id, wifiOnly) }
        override fun pause(id: ModelId) { paused += id }
        override suspend fun availableSpace() = 10_000L
        override suspend fun shortageFor(ids: Collection<ModelId>) = short
    }

    private val reach = MutableStateFlow(Reach.MOBILE)

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.open(downloads: FakeDownloads, canUseNetwork: Boolean = true): ModelDownloadViewModel {
        val viewModel = ModelDownloadViewModel(downloads, { reach }, AppEdition("1", canUseNetwork))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.offer.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.unfinished.collect {} }
        return viewModel
    }

    private val ModelDownloadViewModel.offered: List<ModelId>? get() = offer.value?.models?.map { it.spec.id }

    @Test
    fun `앱을 켰는데 모델이 없으면 없는 것만 권한다`() = runTest {
        val both = open(FakeDownloads(absent(ModelId.ASR_F16), absent(asr), absent(speakers)))
        assertThat(both.offer.value).isNull()
        both.onLaunch { false }
        assertThat(both.offered).containsExactly(asr, speakers)
        assertThat(both.offer.value!!.remainingBytes).isEqualTo(2_352_361_856 + 198_540_544)

        val one = open(FakeDownloads(installed(asr), absent(speakers)))
        one.onLaunch { false }
        assertThat(one.offered).containsExactly(speakers)

        val none = open(FakeDownloads(absent(ModelId.ASR_F16), installed(asr), installed(speakers)))
        none.onLaunch { false }
        assertThat(none.offer.value).isNull()
    }

    @Test
    fun `파일로만 설치하는 모델은 켤 때 권하지 않고, 받을 것이 남았다고도 하지 않는다`() = runTest {
        val npu = ModelId.NPU_ENCODER
        val stopped = InstallActivity.Stopped(1, 2, null)
        val old = installed(npu, sha256 = "옛 판")
        for (state in listOf(absent(npu), old, status(stopped, npu), old.copy(activity = stopped))) {
            val ready = open(FakeDownloads(installed(asr), state, installed(speakers)))
            ready.onLaunch { false }
            assertThat(ready.offer.value).isNull()
            assertThat(ready.unfinished.value).isEmpty()

            val missing = open(FakeDownloads(absent(asr), state, installed(speakers)))
            missing.onLaunch { false }
            assertThat(missing.offered).containsExactly(asr)
        }
    }

    @Test
    fun `나중에로 닫으면 같은 실행에서는 다시 뜨지 않고, 다시 켜면 또 뜬다`() = runTest {
        val downloads = FakeDownloads(absent(asr), absent(speakers))
        val viewModel = open(downloads)
        viewModel.onLaunch { false }
        viewModel.close()
        assertThat(viewModel.offer.value).isNull()
        viewModel.onLaunch { false }
        assertThat(viewModel.offer.value).isNull()
        assertThat(downloads.asked).isEmpty()

        val again = open(downloads)
        again.onLaunch { false }
        assertThat(again.offered).containsExactly(asr, speakers)
    }

    @Test
    fun `녹음하거나 공유 파일을 받는 중에 켰으면 그 실행에서는 권하지 않는다`() = runTest {
        var isBusy = true
        val viewModel = open(FakeDownloads(absent(asr)))
        viewModel.onLaunch { isBusy }
        isBusy = false
        viewModel.onLaunch { isBusy }
        assertThat(viewModel.offer.value).isNull()
    }

    @Test
    fun `디스크를 읽는 사이에 녹음을 시작해도 가리지 않는다`() = runTest {
        var isBusy = false
        val downloads = FakeDownloads().apply { statuses.value = null }
        val viewModel = open(downloads)
        viewModel.onLaunch { isBusy }
        isBusy = true
        downloads.statuses.value = listOf(absent(asr))
        assertThat(viewModel.offer.value).isNull()
    }

    @Test
    fun `받고 있거나 기다리는 것이 있으면 안내 대신 홈에 보인다`() = runTest {
        val waiting = status(InstallActivity.Waiting(0, 1), asr, InstallRequest.Download(asr, wifiOnly = true))
        for (now in listOf(receiving(asr, 5, wifiOnly = true), waiting)) {
            val viewModel = open(FakeDownloads(now, absent(speakers)))
            viewModel.onLaunch { false }
            assertThat(viewModel.offer.value).isNull()
            assertThat(viewModel.unfinished.value).containsExactly(now)
        }
        // 고른 파일에서 옮기는 것과 설치를 마친 것은 받는 일이 아니다.
        val fromFile = status(InstallActivity.Receiving(1, 2, 0), asr, InstallRequest.LocalFile(asr, "content://1"))
        assertThat(open(FakeDownloads(fromFile, installed(speakers))).unfinished.value).isEmpty()
    }

    @Test
    fun `받다 멈춘 것은 다시 켤 때 남은 크기로 권한다`() = runTest {
        val viewModel = open(FakeDownloads(status(InstallActivity.Stopped(2_000_000_000, 2_352_361_856, null), asr), installed(speakers)))
        viewModel.onLaunch { false }
        assertThat(viewModel.offer.value!!.remainingBytes).isEqualTo(352_361_856)
    }

    @Test
    fun `고른 연결로 권한 모델을 모두 맡기고, 그 자리에서 다른 연결로 바꿀 수 있다`() = runTest {
        val downloads = FakeDownloads(absent(asr), absent(speakers))
        val viewModel = open(downloads)
        viewModel.onLaunch { false }
        assertThat(viewModel.offer.value!!.isWifiOnly).isNull()
        viewModel.download(wifiOnly = true)
        assertThat(downloads.asked).containsExactly(InstallRequest.Download(asr, true), InstallRequest.Download(speakers, true))

        downloads.statuses.value = listOf(receiving(asr, 5, wifiOnly = true), receiving(speakers, 0, wifiOnly = true))
        assertThat(viewModel.offer.value!!.isUnderWay).isTrue()
        assertThat(viewModel.offer.value!!.isWifiOnly).isTrue()
        downloads.asked.clear()
        viewModel.download(wifiOnly = false)
        assertThat(downloads.asked).containsExactly(InstallRequest.Download(asr, false), InstallRequest.Download(speakers, false))
    }

    @Test
    fun `다 받으면 닫히고, 나중에 모델을 지워도 저절로 뜨지 않는다`() = runTest {
        val downloads = FakeDownloads(absent(asr), absent(speakers))
        val viewModel = open(downloads)
        viewModel.onLaunch { false }
        downloads.statuses.value = listOf(installed(asr), absent(speakers))
        assertThat(viewModel.offered).containsExactly(speakers)
        downloads.statuses.value = listOf(installed(asr), installed(speakers))
        assertThat(viewModel.offer.value).isNull()
        downloads.statuses.value = listOf(absent(asr), installed(speakers))
        assertThat(viewModel.offer.value).isNull()
    }

    @Test
    fun `전사하려다 열면 없는 것을 권하고, 없는 것이 없으면 모델 관리에 맡긴다`() = runTest {
        val missing = open(FakeDownloads(receiving(asr, 5, wifiOnly = true), absent(speakers)))
        assertThat(missing.askMissing()).isTrue()
        assertThat(missing.offered).containsExactly(asr, speakers)
        assertThat(missing.offer.value!!.isUnderWay).isFalse()

        val ready = open(FakeDownloads(installed(asr), installed(speakers)))
        assertThat(ready.askMissing()).isFalse()
        assertThat(ready.offer.value).isNull()
    }

    @Test
    fun `인터넷을 쓰지 않는 판에서는 받자고 하지 않는다`() = runTest {
        val viewModel = open(FakeDownloads(status(InstallActivity.Stopped(1, 2, null), asr), absent(speakers)), canUseNetwork = false)
        viewModel.onLaunch { false }
        assertThat(viewModel.offer.value).isNull()
        assertThat(viewModel.askMissing()).isFalse()
        assertThat(viewModel.unfinished.value).isEmpty()
    }

    @Test
    fun `공간을 비우고 돌아오면 다시 잰다`() = runTest {
        val downloads = FakeDownloads(absent(asr)).apply { short = 500 }
        val viewModel = open(downloads)
        viewModel.onLaunch { false }
        assertThat(viewModel.offer.value!!.shortBytes).isEqualTo(500)
        downloads.short = 0
        viewModel.lookAgain()
        assertThat(viewModel.offer.value!!.shortBytes).isEqualTo(0)
    }

    @Test
    fun `홈에서 멈추면 받고 있던 것만 멈춘다`() = runTest {
        val downloads = FakeDownloads(receiving(asr, 5, wifiOnly = true), status(InstallActivity.Stopped(1, 2, null), speakers))
        open(downloads).pause()
        assertThat(downloads.paused).containsExactly(asr)
    }

    @Test
    fun `홈에서 멈췄다 이어받으면 차례를 기다리던 모델도 함께 받는다`() = runTest {
        // 차례를 기다리다 멈춘 모델은 받은 것이 없어 처음 상태로 돌아간다.
        val downloads = FakeDownloads(status(InstallActivity.Stopped(1, 2, null), asr), absent(speakers), absent(ModelId.ASR_F16))
        val viewModel = open(downloads)
        assertThat(viewModel.unfinished.value.ids()).containsExactly(asr)
        viewModel.askUnfinished()
        viewModel.download(wifiOnly = true)
        assertThat(downloads.asked).containsExactly(InstallRequest.Download(asr, true), InstallRequest.Download(speakers, true))
    }

    @Test
    fun `파일로 설치하고 있는 모델은 받자고 하지 않는다`() = runTest {
        val fromFile = status(InstallActivity.Receiving(1, 2, 0), asr, InstallRequest.LocalFile(asr, "content://1"))
        val both = open(FakeDownloads(fromFile, absent(speakers)))
        assertThat(both.askMissing()).isTrue()
        assertThat(both.offered).containsExactly(speakers)
        assertThat(open(FakeDownloads(fromFile, installed(speakers))).askMissing()).isFalse()
    }

    @Test
    fun `이미 고른 방법은 막아 두되 끊겨서 쉬는 중이면 다시 누를 수 있다`() = runTest {
        fun offer(now: ModelStatus, short: Long = 0) = DownloadOffer(listOf(now), freeBytes = 0, short, Reach.WIFI)
        val request = InstallRequest.Download(asr, wifiOnly = true)
        assertThat(listOf(true, false).map(offer(absent(asr))::canChoose)).containsExactly(true, true)
        assertThat(listOf(true, false).map(offer(absent(asr), short = 1)::canChoose)).containsExactly(false, false)
        assertThat(listOf(true, false).map(offer(receiving(asr, 5, wifiOnly = true))::canChoose)).containsExactly(false, true).inOrder()
        val retrying = status(InstallActivity.Waiting(1, 2, InstallActivity.Waiting.Why.RETRY), asr, request)
        assertThat(listOf(true, false).map(offer(retrying)::canChoose)).containsExactly(true, true)
        // 다 받아 확인만 남았다.
        assertThat(offer(status(InstallActivity.Verifying(1, 2), asr, request)).hasChoice).isFalse()
        assertThat(offer(retrying).hasChoice).isTrue()
    }
}
