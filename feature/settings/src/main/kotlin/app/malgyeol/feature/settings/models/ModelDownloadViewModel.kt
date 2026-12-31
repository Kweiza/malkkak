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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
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
 * @property leftOut 권하는 것 가운데 받지 않기로 한 것. 크기와 모자란 공간을 셀 때도 뺀다
 */
internal data class DownloadOffer(
    val models: List<ModelStatus>,
    val freeBytes: Long,
    val shortBytes: Long,
    val reach: Reach,
    val leftOut: Set<ModelId> = emptySet(),
) {
    /** 누르면 받을 것. */
    val chosen: List<ModelStatus> get() = models.filter { it.spec.id !in leftOut }

    val remainingBytes: Long get() = chosen.sumOf(ModelStatus::remainingBytes)

    val isUnderWay: Boolean get() = chosen.all(ModelStatus::isInProgress)

    /** 모두 같은 방법으로 받고 있을 때 그것이 Wi-Fi 만 쓰는 것인지. 아직 고르지 않은 것이 있으면 null. */
    val isWifiOnly: Boolean? get() = chosen.unchecked().map { (it.request as? InstallRequest.Download)?.wifiOnly }.distinct().singleOrNull()

    /** 모두 연결을 기다리느라 받지 못하고 있다. */
    val isHeldUp: Boolean get() = chosen.unchecked().let { left -> left.isNotEmpty() && left.all { it.isHeldUp(reach) } }

    /** 다 받아 확인만 남았으면 고를 것이 없다. */
    val hasChoice: Boolean get() = remainingBytes > 0

    /** 없어도 되는 모델만 권한다. */
    val isExtraOnly: Boolean get() = models.all { it.spec.id.isOptional }

    /** 이 휴대폰의 칩에서 재 보았는가. 재지 않은 칩에는 얼마나 빠른지 말하지 않는다. */
    val isMeasured: Boolean get() = models.all { it.spec.isMeasured }

    /** [wifiOnly] 로 받기를 누를 수 있는가. 이미 그렇게 받고 있으면 막고, 끊겨서 쉬는 중이면 바로 다시 해 볼 수 있게 한다. */
    fun canChoose(wifiOnly: Boolean): Boolean = shortBytes == 0L && (isWifiOnly != wifiOnly || chosen.any(ModelStatus::isRetrying))
}

private val ModelStatus.isRetrying: Boolean get() = (activity as? InstallActivity.Waiting)?.why == InstallActivity.Waiting.Why.RETRY

/** 고른 파일에서 설치하고 있다. 내려받을 것이 아니다. */
private val ModelStatus.isFromFile: Boolean get() = request is InstallRequest.LocalFile

/** 내려받을 것이 남았다. */
private val ModelStatus.isLeft: Boolean get() = spec.isUsable && (installed == null || hasUpdate) && !isFromFile

/** 없어도 되는 모델인데 지금 받을 수 있다. 이 휴대폰에서 돌지 않는 모델은 목록에 없으니 여기에도 없다. */
private val ModelStatus.isExtra: Boolean get() = spec.id.isOptional && installed == null && isLeft && !isInProgress

/** 앱에 있어야 하는데 없는 모델. 그것을 받을지 물을 때만 없어도 되는 모델도 함께 권한다. 모두 받고 있으면 이미 답한 것이다. */
private fun List<ModelStatus>.missingWithExtras(): List<ModelStatus> {
    val missing = filter { it.isMissing && it.isLeft }
    return if (missing.all { it.isInProgress }) missing else missing + filter { it.isExtra }
}

/** 앱을 켤 때 권할 모델. 받고 있거나 기다리는 것이 있으면 사용자가 이미 고른 일이라 다시 묻지 않는다. */
internal fun List<ModelStatus>.toOfferOnLaunch(wish: OptionalWish): Set<ModelId> = when {
    any { it.isMissing && it.isInProgress } -> emptySet()
    any(ModelStatus::isMissing) -> missingWithExtras().ids()
    // 받다 멈춘 것은 홈에 남아 있다.
    wish == OptionalWish.UNASKED -> filter { it.isExtra && it.activity == null }.ids()
    else -> emptySet()
}

/** 권하는 것 가운데 이것은 빼고 받을 수 있는가. 이것만 권할 때 받지 않으려면 닫으면 된다. */
internal fun List<ModelStatus>.canLeaveOut(status: ModelStatus): Boolean = status.isExtra && any { !it.spec.id.isOptional }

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
    private val wish: OptionalModelWish,
    private val edition: AppEdition,
) : ViewModel() {
    /** @property isExtraWanted 없어도 되는 모델을 받을지 이 안내에서 고른 것. 손대지 않았으면 null */
    private data class Question(val ids: Set<ModelId> = emptySet(), val isExtraWanted: Boolean? = null)

    /** @property shortWithoutExtras 빼고 받을 수 있는 것을 뺐을 때 모자란 공간 */
    private data class Space(val freeBytes: Long, val shortBytes: Long, val shortWithoutExtras: Long)

    private var hasLaunched = false
    private val asked = MutableStateFlow(Question())

    /** 공간을 비우고 돌아왔을 때 다시 재게 한다. */
    private val looks = MutableStateFlow(0)

    internal val reach: StateFlow<Reach?> = connection.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 권하는 것이 없거나 다 받았으면 null. */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val offer: StateFlow<DownloadOffer?> = asked.map { it.ids }.distinctUntilChanged().flatMapLatest { ids ->
        if (ids.isEmpty()) return@flatMapLatest flowOf(null)
        val questions = asked.filter { it.ids == ids }
        combine(downloads.statuses.filterNotNull(), observeSpace(ids), reach.filterNotNull(), questions, wish.observe()) { all, space, reach, question, answer ->
            val models = all.offered(ids)
            val extras = models.filter(models::canLeaveOut)
            val isLeftOut = !(question.isExtraWanted ?: isExtraWantedAtFirst(answer, space))
            DownloadOffer(
                models, space.freeBytes, if (isLeftOut) space.shortWithoutExtras else space.shortBytes, reach,
                leftOut = if (isLeftOut) extras.ids() else emptySet(),
            ).takeIf { models.isNotEmpty() }
        }.onEach { if (it == null) close() } // 다 받았다. 남겨 두면 나중에 모델을 지울 때 다시 뜬다.
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 뺐을 때와 넣었을 때를 미리 함께 잰다. 고를 때마다 디스크를 재면 고른 것이 늦게 반영돼, 뺀 것까지 받을 수 있다. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeSpace(ids: Set<ModelId>): Flow<Space> =
        combine(downloads.observeSteps(), looks) { all, _ -> all.offered(ids) }.mapLatest { models ->
            val extras = models.filter(models::canLeaveOut).ids()
            Space(downloads.availableSpace(), downloads.shortageFor(ids), downloads.shortageFor(ids - extras))
        }

    /**
     * 손대기 전에 체크해 둘지. 전에 뺐으면 받다 만 것이 있어도 빼 둔다.
     * 이것 때문에만 공간이 모자라도 풀어 둔다. 체크해 두면 받아야 하는 것까지 받을 수 없어 보인다.
     */
    private fun isExtraWantedAtFirst(answer: OptionalWish, space: Space): Boolean =
        answer != OptionalWish.DECLINED && !(space.shortBytes > 0 && space.shortWithoutExtras == 0L)

    /** 받는 차례대로다. 없어도 되는 모델이 맨 끝이다. */
    private fun List<ModelStatus>.offered(ids: Set<ModelId>) =
        filter { it.spec.id in ids && it.isLeft }.sortedBy { it.spec.id.isOptional }

    /** 홈에 보일 것. */
    internal val unfinished: StateFlow<List<ModelStatus>> = downloads.statuses
        .map { all -> all?.takeIf { edition.canUseNetwork }?.unfinishedDownloads().orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * 앱을 켰다. 모델이 없으면 안내한다. 없어도 되는 모델만 없으면 한 번만 권한다.
     *
     * @param isBusy 사용자가 다른 일을 하러 켰는가. 그러면 이번 실행에서는 먼저 말을 걸지 않는다
     */
    fun onLaunch(isBusy: () -> Boolean) {
        if (hasLaunched || !edition.canUseNetwork) return
        hasLaunched = true
        if (isBusy()) return
        viewModelScope.launch {
            val all = downloads.statuses.filterNotNull().first()
            val answer = wish.observe().first()
            val ids = all.toOfferOnLaunch(answer)
            // 파일로 설치해 둔 사람에게는 나중에 지운 뒤에도 권하지 않는다.
            if (answer == OptionalWish.UNASKED && all.any { it.spec.id.isOptional && it.installed != null }) wish.save(true)
            // 디스크를 읽는 사이에 녹음을 시작했을 수 있다.
            if (isBusy() || !asked.compareAndSet(Question(), Question(ids))) return@launch
            // 답하지 않고 앱을 닫아도 다시 묻지 않게, 묻는 순간에 적는다.
            if (ids.isNotEmpty() && all.offered(ids).all { it.spec.id.isOptional }) wish.save(false)
        }
    }

    /** @return 여기서 받을 것이 없으면 false. 그때는 모델 관리로 간다 */
    fun askMissing(): Boolean {
        val missing = downloads.statuses.value.orEmpty().missingWithExtras()
        if (!edition.canUseNetwork || missing.isEmpty()) return false
        ask(missing.ids())
        return true
    }

    /**
     * 홈에서 멈춘 것을 이어받는다.
     *
     * 차례를 기다리다 멈춘 모델은 받은 것이 없어 홈에 보이지 않는다. 없는 모델을 모두 권해야 빠지지 않는다.
     */
    internal fun askUnfinished() = ask((downloads.statuses.value.orEmpty().missingWithExtras() + unfinished.value).ids())

    fun ask(ids: Set<ModelId>) {
        asked.value = Question(ids)
    }

    fun close() = ask(emptySet())

    /** 없어도 되는 모델을 함께 받을지. */
    internal fun wantExtra(isWanted: Boolean) = asked.update { it.copy(isExtraWanted = isWanted) }

    internal fun lookAgain() = looks.update { it + 1 }

    internal fun download(wifiOnly: Boolean) {
        val offer = offer.value ?: return
        val chosen = offer.chosen
        if (offer.models.any { it.spec.id.isOptional }) {
            viewModelScope.launch { wish.save(chosen.any { it.spec.id.isOptional }) }
        }
        // 뺀 것은 여기서 놓는다. 남겨 두면 나머지를 다 받은 뒤에 그것만 권하는 창으로 바뀐다.
        ask(chosen.ids())
        chosen.forEach { downloads.download(it.spec.id, wifiOnly) }
    }

    internal fun pause() = unfinished.value.filter(ModelStatus::isInProgress).forEach { downloads.pause(it.spec.id) }
}
