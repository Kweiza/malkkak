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
import kotlinx.coroutines.delay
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
        val sizes = mutableMapOf<ModelId, Long>()
        var measureMillis = 0L
        override fun download(id: ModelId, wifiOnly: Boolean) { asked += InstallRequest.Download(id, wifiOnly) }
        override fun pause(id: ModelId) { paused += id }
        override suspend fun availableSpace() = 10_000L.also { delay(measureMillis) }
        override suspend fun shortageFor(ids: Collection<ModelId>) = short + ids.sumOf { sizes[it] ?: 0 }
    }

    /** 앱을 다시 켜도 남는 답. */
    private class FakeWish(first: OptionalWish = OptionalWish.UNASKED) : OptionalModelWish {
        val answer = MutableStateFlow(first)
        override fun observe() = answer
        override suspend fun save(isWanted: Boolean) { answer.value = if (isWanted) OptionalWish.WANTED else OptionalWish.DECLINED }
    }

    private val npu = ModelId.NPU_ENCODER
    private val reach = MutableStateFlow(Reach.MOBILE)
    private val wish = FakeWish()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.open(downloads: FakeDownloads, canUseNetwork: Boolean = true): ModelDownloadViewModel {
        val viewModel = ModelDownloadViewModel(downloads, { reach }, wish, AppEdition("1", canUseNetwork))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.offer.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.unfinished.collect {} }
        return viewModel
    }

    private val ModelDownloadViewModel.offered: List<ModelId>? get() = offer.value?.models?.map { it.spec.id }

    private val ModelDownloadViewModel.chosen: List<ModelId>? get() = offer.value?.chosen?.map { it.spec.id }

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
    fun `전사를 못 하는 휴대폰에는 켤 때도 전사하려 할 때도 홈에서도 받기를 권하지 않는다`() = runTest {
        val stopped = status(InstallActivity.Stopped(1, 2, null), speakers)
        val viewModel = open(FakeDownloads(absent(asr).onRecordOnlyPhone(), absent(npu).onRecordOnlyPhone(), stopped.onRecordOnlyPhone()))
        viewModel.onLaunch { false }
        assertThat(viewModel.offer.value).isNull()
        assertThat(viewModel.askMissing()).isFalse()
        assertThat(viewModel.unfinished.value).isEmpty()
    }

    @Test
    fun `NPU 를 쓸 수 있는 휴대폰에서는 빠른 전사도 함께 권하고, 빼면 크기와 공간에서도 빠진다`() = runTest {
        val downloads = FakeDownloads(absent(asr), absent(npu), absent(speakers)).apply { sizes += mapOf(asr to 5, npu to 7) }
        val viewModel = open(downloads)
        viewModel.onLaunch { false }
        assertThat(viewModel.offered).containsExactly(asr, speakers, npu).inOrder()
        assertThat(viewModel.chosen).containsExactly(asr, speakers, npu).inOrder()
        assertThat(viewModel.offer.value!!.remainingBytes).isEqualTo(2_352_361_856 + 2_332_126_281 + 198_540_544)
        assertThat(viewModel.offer.value!!.shortBytes).isEqualTo(12)
        assertThat(viewModel.offer.value!!.canChoose(wifiOnly = true)).isFalse()
        // 뺄 수 있는 것은 없어도 되는 모델뿐이다.
        assertThat(viewModel.offer.value!!.models.filter(viewModel.offer.value!!.models::canLeaveOut).ids()).containsExactly(npu)

        viewModel.wantExtra(false)
        assertThat(viewModel.offered).containsExactly(asr, npu, speakers)
        assertThat(viewModel.chosen).containsExactly(asr, speakers)
        assertThat(viewModel.offer.value!!.remainingBytes).isEqualTo(2_352_361_856 + 198_540_544)
        assertThat(viewModel.offer.value!!.shortBytes).isEqualTo(5)
        viewModel.wantExtra(true)
        assertThat(viewModel.chosen).containsExactly(asr, npu, speakers)
    }

    @Test
    fun `빠른 전사 때문에만 공간이 모자라면 빼 둔 채로 권해 나머지는 바로 받을 수 있다`() = runTest {
        val downloads = FakeDownloads(absent(asr), absent(npu), absent(speakers)).apply { sizes[npu] = 7 }
        val viewModel = open(downloads)
        viewModel.onLaunch { false }
        assertThat(viewModel.offered).containsExactly(asr, speakers, npu)
        assertThat(viewModel.chosen).containsExactly(asr, speakers)
        assertThat(viewModel.offer.value!!.canChoose(wifiOnly = true)).isTrue()
        // 그래도 넣어 보면 얼마가 모자란지 알린다.
        viewModel.wantExtra(true)
        assertThat(viewModel.chosen).containsExactly(asr, speakers, npu)
        assertThat(viewModel.offer.value!!.shortBytes).isEqualTo(7)
        assertThat(viewModel.offer.value!!.canChoose(wifiOnly = true)).isFalse()
    }

    @Test
    fun `공간을 재는 데 오래 걸려도 받기를 누르면 마지막에 고른 대로 맡긴다`() = runTest {
        val downloads = FakeDownloads(absent(asr), absent(npu))
        val viewModel = open(downloads)
        viewModel.onLaunch { false }
        downloads.measureMillis = 60_000
        viewModel.wantExtra(false)
        viewModel.download(wifiOnly = false)
        assertThat(downloads.asked.map { it.id }).containsExactly(asr)
        assertThat(wish.answer.value).isEqualTo(OptionalWish.DECLINED)
    }

    @Test
    fun `받아야 하는 것을 모두 받고 있으면 그것만 보이고, 다 받은 뒤에 빠른 전사를 권하는 창으로 바뀌지 않는다`() = runTest {
        val downloads = FakeDownloads(receiving(asr, 1, wifiOnly = true), absent(npu), installed(speakers))
        val viewModel = open(downloads)
        assertThat(viewModel.askMissing()).isTrue()
        assertThat(viewModel.offered).containsExactly(asr)
        assertThat(viewModel.offer.value!!.isUnderWay).isTrue()
        downloads.statuses.value = listOf(installed(asr), absent(npu), installed(speakers))
        assertThat(viewModel.offer.value).isNull()
    }

    @Test
    fun `빼고 받으면 나머지만 맡기고, 다 받은 뒤에도 뺀 것을 다시 권하지 않는다`() = runTest {
        val downloads = FakeDownloads(absent(asr), absent(npu), installed(speakers))
        val viewModel = open(downloads)
        viewModel.onLaunch { false }
        viewModel.wantExtra(false)
        viewModel.download(wifiOnly = true)
        assertThat(downloads.asked).containsExactly(InstallRequest.Download(asr, true))
        assertThat(viewModel.offered).containsExactly(asr)
        downloads.statuses.value = listOf(installed(asr), absent(npu), installed(speakers))
        assertThat(viewModel.offer.value).isNull()

        val again = open(downloads)
        again.onLaunch { false }
        assertThat(again.offer.value).isNull()
        // 나중에 전사 모델을 지워 다시 권할 때도 뺀 채로 묻는다.
        downloads.statuses.value = listOf(absent(asr), absent(npu), installed(speakers))
        assertThat(again.askMissing()).isTrue()
        assertThat(again.offered).containsExactly(asr, npu)
        assertThat(again.chosen).containsExactly(asr)
    }

    @Test
    fun `함께 받기로 하면 모두 맡기고, 멈췄다 이어받을 때도 빠지지 않는다`() = runTest {
        val downloads = FakeDownloads(absent(asr), absent(npu), absent(speakers))
        val viewModel = open(downloads)
        viewModel.onLaunch { false }
        viewModel.download(wifiOnly = false)
        val all = listOf(asr, npu, speakers).map { InstallRequest.Download(it, wifiOnly = false) }
        assertThat(downloads.asked).containsExactlyElementsIn(all)
        assertThat(wish.answer.value).isEqualTo(OptionalWish.WANTED)

        // 차례를 기다리다 멈춘 것은 받은 것이 없어 처음 상태로 돌아간다.
        downloads.asked.clear()
        downloads.statuses.value = listOf(status(InstallActivity.Stopped(1, 2, null), asr), absent(npu), absent(speakers))
        viewModel.askUnfinished()
        viewModel.download(wifiOnly = false)
        assertThat(downloads.asked).containsExactlyElementsIn(all)

        // 그것만 받다 멈췄으면 그것만 이어받는다.
        downloads.asked.clear()
        downloads.statuses.value = listOf(installed(asr), status(InstallActivity.Stopped(1, 2, null), npu), installed(speakers))
        assertThat(viewModel.unfinished.value.ids()).containsExactly(npu)
        viewModel.askUnfinished()
        viewModel.download(wifiOnly = false)
        assertThat(downloads.asked).containsExactly(InstallRequest.Download(npu, wifiOnly = false))
    }

    @Test
    fun `받다 멈춘 빠른 전사를 빼고 나머지를 받으면, 홈에서 다시 열어도 빠져 있다`() = runTest {
        val stopped = status(InstallActivity.Stopped(1_000, 2_332_126_281, problem = null), npu)
        val downloads = FakeDownloads(absent(asr), stopped, absent(speakers))
        val viewModel = open(downloads)
        viewModel.askUnfinished()
        assertThat(viewModel.chosen).containsExactly(asr, speakers, npu)
        viewModel.wantExtra(false)
        viewModel.download(wifiOnly = true)
        viewModel.close()

        downloads.statuses.value = listOf(receiving(asr, 1, wifiOnly = true), stopped, receiving(speakers, 1, wifiOnly = true))
        viewModel.askUnfinished()
        viewModel.download(wifiOnly = false)
        assertThat(downloads.asked.map { it.id }).doesNotContain(npu)
    }

    @Test
    fun `두 모델이 이미 있으면 빠른 전사를 한 번만 권하고, 닫으면 다시 켜도 묻지 않는다`() = runTest {
        val downloads = FakeDownloads(installed(asr), absent(npu), installed(speakers))
        val viewModel = open(downloads)
        viewModel.onLaunch { false }
        assertThat(viewModel.offered).containsExactly(npu)
        assertThat(viewModel.chosen).containsExactly(npu) // 이것만 권하면 뺄 것이 없다. 받지 않으려면 닫는다.
        assertThat(viewModel.offer.value!!.isExtraOnly).isTrue()
        viewModel.close()
        repeat(2) {
            val again = open(downloads)
            again.onLaunch { false }
            assertThat(again.offer.value).isNull()
        }
        assertThat(downloads.asked).isEmpty()

        // 모델 관리에서는 언제든 받을 수 있고, 받기로 하면 답이 바뀐다.
        viewModel.ask(setOf(npu))
        assertThat(viewModel.chosen).containsExactly(npu)
        viewModel.download(wifiOnly = true)
        assertThat(downloads.asked).containsExactly(InstallRequest.Download(npu, true))
        assertThat(wish.answer.value).isEqualTo(OptionalWish.WANTED)
    }

    @Test
    fun `닫지 않고 앱이 꺼졌어도 빠른 전사만 권하는 것은 한 번이다`() = runTest {
        val downloads = FakeDownloads(installed(asr), absent(npu), installed(speakers))
        val viewModel = open(downloads)
        viewModel.onLaunch { false }
        assertThat(viewModel.offered).containsExactly(npu)
        val again = open(downloads)
        again.onLaunch { false }
        assertThat(again.offer.value).isNull()
    }

    @Test
    fun `바빠서 권하지 못했으면 다음에 켤 때 권한다`() = runTest {
        val downloads = FakeDownloads(installed(asr), absent(npu), installed(speakers))
        open(downloads).onLaunch { true }
        val next = open(downloads)
        next.onLaunch { false }
        assertThat(next.offered).containsExactly(npu)
    }

    @Test
    fun `빠른 전사를 이미 설치했으면 권하지 않고, 나중에 지워도 묻지 않는다`() = runTest {
        val downloads = FakeDownloads(installed(asr), installed(npu), installed(speakers))
        val viewModel = open(downloads)
        viewModel.onLaunch { false }
        assertThat(viewModel.offer.value).isNull()
        downloads.statuses.value = listOf(installed(asr), absent(npu), installed(speakers))
        val again = open(downloads)
        again.onLaunch { false }
        assertThat(again.offer.value).isNull()

        // 전사 모델만 없을 때도 설치한 것은 권하지 않는다.
        val missing = open(FakeDownloads(absent(asr), installed(npu), installed(speakers)))
        missing.onLaunch { false }
        assertThat(missing.offered).containsExactly(asr)
    }

    @Test
    fun `빠른 전사를 받고 있거나 파일로 설치하고 있으면 권하지 않는다`() = runTest {
        val fromFile = status(InstallActivity.Receiving(1, 2, 0), npu, InstallRequest.LocalFile(npu, "content://1"))
        for (now in listOf(receiving(npu, 5, wifiOnly = true), fromFile, status(InstallActivity.Stopped(1, 2, null), npu))) {
            val ready = open(FakeDownloads(installed(asr), now, installed(speakers)))
            ready.onLaunch { false }
            assertThat(ready.offer.value).isNull()
        }
        // 받고 있는 것은 이미 고른 일이다. 없는 전사 모델만 권한다.
        val missing = open(FakeDownloads(absent(asr), receiving(npu, 5, wifiOnly = true), installed(speakers)))
        missing.onLaunch { false }
        assertThat(missing.offered).containsExactly(asr)
    }

    @Test
    fun `NPU 를 쓰지 않기로 했으면 빠른 전사를 권하지 않고, 함께 물을 때는 빼 둔다`() = runTest {
        wish.answer.value = OptionalWish.DECLINED
        val ready = open(FakeDownloads(installed(asr), absent(npu), installed(speakers)))
        ready.onLaunch { false }
        assertThat(ready.offer.value).isNull()

        val missing = open(FakeDownloads(absent(asr), absent(npu), installed(speakers)))
        missing.onLaunch { false }
        assertThat(missing.offered).containsExactly(asr, npu)
        assertThat(missing.chosen).containsExactly(asr)
        missing.wantExtra(true)
        assertThat(missing.chosen).containsExactly(asr, npu)
    }

    @Test
    fun `빠른 전사만 없으면 전사하려고 할 때는 막지 않는다`() = runTest {
        assertThat(open(FakeDownloads(installed(asr), absent(npu), installed(speakers))).askMissing()).isFalse()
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

    @Test
    fun `녹음 때문에 확인을 쉬는 모델은 연결을 고르고 기다리는 일에 넣지 않는다`() {
        fun offer(vararg models: ModelStatus) = DownloadOffer(models.toList(), freeBytes = 0, shortBytes = 0, Reach.MOBILE)
        val checking = status(InstallActivity.Verifying(0, 2, isYielding = true), asr)
        val waiting = status(InstallActivity.Waiting(1, 2), ModelId.DIARIZATION, InstallRequest.Download(ModelId.DIARIZATION, wifiOnly = true))
        assertThat(offer(checking, waiting).isWifiOnly).isTrue()
        assertThat(offer(checking, waiting).canChoose(wifiOnly = true)).isFalse()
        assertThat(offer(checking, waiting).isHeldUp).isTrue()
        assertThat(offer(checking, absent(ModelId.DIARIZATION)).isHeldUp).isFalse()
        assertThat(offer(checking).isHeldUp).isFalse()
    }
}
