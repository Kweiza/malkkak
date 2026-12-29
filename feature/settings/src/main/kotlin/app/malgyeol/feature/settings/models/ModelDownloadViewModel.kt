package app.malgyeol.feature.settings.models

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.modelmanager.InstallActivity
import app.malgyeol.core.modelmanager.InstallRequest
import app.malgyeol.core.modelmanager.ModelDownloads
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.feature.settings.AppEdition
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 받자고 권하는 모델과, 받는 데 드는 것.
 *
 * @property models 아직 다 받지 않은 것만 있다. 받기 시작한 뒤에는 어디까지 받았는지도 여기에 있다
 * @property shortBytes 모두 받으려면 더 비워야 하는 크기
 */
internal data class DownloadOffer(val models: List<ModelStatus>, val freeBytes: Long, val shortBytes: Long, val reach: Reach) {
    val remainingBytes: Long get() = models.sumOf(ModelStatus::remainingBytes)

    val isUnderWay: Boolean get() = models.all(ModelStatus::isInProgress)

    /** 모두 같은 방법으로 받고 있을 때 그것이 Wi-Fi 만 쓰는 것인지. 아직 고르지 않은 것이 있으면 null. */
    val isWifiOnly: Boolean? get() = models.map { (it.request as? InstallRequest.Download)?.wifiOnly }.distinct().singleOrNull()

    /** 다 받아 확인만 남았으면 고를 것이 없다. */
    val hasChoice: Boolean get() = remainingBytes > 0

    /** [wifiOnly] 로 받기를 누를 수 있는가. 이미 그렇게 받고 있으면 막고, 끊겨서 쉬는 중이면 바로 다시 해 볼 수 있게 한다. */
    fun canChoose(wifiOnly: Boolean): Boolean = shortBytes == 0L && (isWifiOnly != wifiOnly || models.any(ModelStatus::isRetrying))
}

private val ModelStatus.isRetrying: Boolean get() = (activity as? InstallActivity.Waiting)?.why == InstallActivity.Waiting.Why.RETRY

/** 고른 파일에서 설치하고 있다. 내려받을 것이 아니다. */
private val ModelStatus.isFromFile: Boolean get() = request is InstallRequest.LocalFile

/** 앱을 켤 때 권할 모델. 받고 있거나 기다리는 것이 있으면 사용자가 이미 고른 일이라 다시 묻지 않는다. */
internal fun List<ModelStatus>.toOfferOnLaunch(): Set<ModelId> {
    val missing = filter(ModelStatus::isMissing)
    return if (missing.any(ModelStatus::isInProgress)) emptySet() else missing.ids()
}

/** 내려받을 것이 남았다. */
private val ModelStatus.isLeft: Boolean get() = spec.canDownload && (isMissing || hasUpdate) && !isFromFile

/** 내려받다 아직 끝나지 않은 것. */
internal fun List<ModelStatus>.unfinishedDownloads(): List<ModelStatus> = filter { it.isLeft && it.activity != null }

internal fun List<ModelStatus>.ids(): Set<ModelId> = map { it.spec.id }.toSet()

/** 설치하거나 지울 때만 달라지므로 진행률마다 다시 재지 않는다. */
internal fun ModelDownloads.observeSteps(): Flow<List<ModelStatus>> =
    statuses.filterNotNull().distinctUntilChangedBy { all -> all.map { it.installed to it.activity?.javaClass } }

/**
 * 모델을 받자고 안내하고 어느 연결로 받을지 고르게 하는 일. 앱에 하나뿐이다.
 *
 * 켤 때의 안내, 모델 없이 전사하려고 할 때, 홈의 진행률, 모델 관리가 모두 이것을 연다.
 * 화면이 새로 만들어져도 남고 앱을 다시 켜면 새로 생기므로, 같은 실행 안에서는 한 번만 먼저 말을 건다.
 */
@HiltViewModel
class ModelDownloadViewModel @Inject constructor(
    private val downloads: ModelDownloads,
    connection: DownloadConnection,
    private val edition: AppEdition,
) : ViewModel() {
    private var hasLaunched = false
    private val asked = MutableStateFlow(emptySet<ModelId>())

    /** 공간을 비우고 돌아왔을 때 다시 재게 한다. */
    private val looks = MutableStateFlow(0)

    internal val reach: StateFlow<Reach?> = connection.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 권하는 것이 없거나 다 받았으면 null. */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val offer: StateFlow<DownloadOffer?> = asked.flatMapLatest { ids ->
        if (ids.isEmpty()) return@flatMapLatest flowOf(null)
        val space = combine(downloads.observeSteps(), looks, ::Pair).mapLatest { downloads.availableSpace() to downloads.shortageFor(ids) }
        combine(downloads.statuses.filterNotNull(), space, reach.filterNotNull()) { all, (free, short), reach ->
            DownloadOffer(all.filter { it.spec.id in ids && it.isLeft }, free, short, reach).takeIf { it.models.isNotEmpty() }
        }.onEach { if (it == null) close() } // 다 받았다. 남겨 두면 나중에 모델을 지울 때 다시 뜬다.
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 홈에 보일 것. */
    internal val unfinished: StateFlow<List<ModelStatus>> = downloads.statuses
        .map { all -> all?.takeIf { edition.canUseNetwork }?.unfinishedDownloads().orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * 앱을 켰다. 모델이 없으면 안내한다.
     *
     * @param isBusy 사용자가 다른 일을 하러 켰는가. 그러면 이번 실행에서는 먼저 말을 걸지 않는다
     */
    fun onLaunch(isBusy: () -> Boolean) {
        if (hasLaunched || !edition.canUseNetwork) return
        hasLaunched = true
        if (isBusy()) return
        viewModelScope.launch {
            val missing = downloads.statuses.filterNotNull().first().toOfferOnLaunch()
            // 디스크를 읽는 사이에 녹음을 시작했을 수 있다.
            if (!isBusy()) asked.compareAndSet(emptySet(), missing)
        }
    }

    /** @return 여기서 받을 것이 없으면 false. 그때는 모델 관리로 간다 */
    fun askMissing(): Boolean {
        val missing = downloads.statuses.value.orEmpty().filter { it.isMissing && it.isLeft }
        if (!edition.canUseNetwork || missing.isEmpty()) return false
        ask(missing.ids())
        return true
    }

    /**
     * 홈에서 멈춘 것을 이어받는다.
     *
     * 차례를 기다리다 멈춘 모델은 받은 것이 없어 홈에 보이지 않는다. 없는 모델을 모두 권해야 빠지지 않는다.
     */
    internal fun askUnfinished() = ask((downloads.statuses.value.orEmpty().filter(ModelStatus::isMissing) + unfinished.value).ids())

    fun ask(ids: Set<ModelId>) {
        asked.value = ids
    }

    fun close() {
        asked.value = emptySet()
    }

    internal fun lookAgain() = looks.update { it + 1 }

    internal fun download(wifiOnly: Boolean) {
        offer.value?.models.orEmpty().forEach { downloads.download(it.spec.id, wifiOnly) }
    }

    internal fun pause() = unfinished.value.filter(ModelStatus::isInProgress).forEach { downloads.pause(it.spec.id) }
}
