package app.malgyeol.core.modelmanager

import app.malgyeol.core.common.UrgentWork
import app.malgyeol.core.modelmanager.InstallActivity.Waiting.Why
import app.malgyeol.core.modelmanager.catalog.DEFAULT_TRANSCRIPTION_MODEL
import app.malgyeol.core.modelmanager.catalog.ModelCatalog
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelSpec
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.core.modelmanager.files.ModelStore
import app.malgyeol.core.modelmanager.install.ConnectionLostException
import app.malgyeol.core.modelmanager.install.DownloadTurns
import app.malgyeol.core.modelmanager.install.InstallFailure
import app.malgyeol.core.modelmanager.install.ModelInstaller
import app.malgyeol.core.modelmanager.install.ModelSpace
import app.malgyeol.core.modelmanager.install.shortageFor
import app.malgyeol.core.modelmanager.install.untilUrgent
import app.malgyeol.core.modelmanager.install.yieldingTo
import app.malgyeol.core.modelmanager.source.ByteSource
import app.malgyeol.core.modelmanager.source.FileByteSource
import app.malgyeol.core.modelmanager.source.HttpByteSource
import app.malgyeol.core.modelmanager.source.LocalFiles
import app.malgyeol.core.modelmanager.source.RebuiltByteSource
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 모델 저장소의 주소. 끝은 `/` 이다. */
data class ModelOrigin(val url: String) {
    companion object {
        val PUBLIC = ModelOrigin("https://huggingface.co/")
    }
}

/** 설치 작업이 끝난 모양. 작업을 돌리는 쪽이 시스템에 알리고 알림을 띄운다. */
sealed interface InstallResult {
    data object Installed : InstallResult

    /** 연결이 끊겼다. 나중에 같은 부탁으로 다시 부르면 이어진다. */
    data object TryLater : InstallResult

    /** 다 모았지만 급한 일([UrgentWork])이 있어 확인을 미뤘다. 그 일이 끝나면 앱이 마저 한다. 틀린 블록이 나오면 사람이 다시 맡긴다. */
    data object Postponed : InstallResult

    data class Failed(val problem: InstallProblem) : InstallResult
}

/**
 * 모델의 설치, 삭제, 확인을 맡는다. 앱에 하나뿐이고, 화면과 엔진은 여기서만 모델을 안다.
 *
 * 디스크가 원본이다. 앱이 죽었다 떠도 폴더와 시스템의 작업 목록만 보고 상태를 되살린다.
 */
class ModelManager internal constructor(
    private val catalog: ModelCatalog,
    private val store: ModelStore,
    private val installer: ModelInstaller,
    private val space: ModelSpace,
    private val files: LocalFiles,
    private val jobs: InstallJobs,
    private val origin: ModelOrigin,
    private val urgent: UrgentWork,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) : InstalledModels, ModelDownloads {
    private val state = MutableStateFlow<List<ModelStatus>?>(null)

    override val statuses: StateFlow<List<ModelStatus>?> = state.asStateFlow()

    /** 한 모델의 파일은 한 번에 한 곳에서만 만진다. */
    private val locks = ModelId.entries.associateWith { Mutex() }

    private val turns = DownloadTurns()

    /** 읽어서 확인하고 있거나 그럴 때를 기다리는 모델. */
    private val checks = ConcurrentHashMap<ModelId, Deferred<InstallResult>>()

    private val loading = scope.launch(io) {
        // 앞 판이 맡긴 것일 수 있다. 쓰지도 못할 것을 몇 GB 받게 두지 않는다.
        catalog.models.filterNot(ModelSpec::isUsable).forEach { jobs.cancel(it.id) }
        state.value = catalog.models.map(::read)
        // 확인을 마치기 전에 앱이 죽은 것. 증서가 있어도 온전한지 아직 모르고, 다 모인 것은 연결이나 작업을 기다릴 까닭이 없다.
        catalog.models.filter { store.isInDoubt(it) || store.isCollected(it) }.forEach(::check)
    }

    /** 맡기고 멈추라는 말을 누른 차례대로 듣는 줄. 뒤바뀌면 화면이 말하는 것과 시스템이 하는 일이 어긋난다. */
    private val orders = Channel<() -> Unit>(Channel.UNLIMITED)

    init {
        // 목록을 읽기 전에 누른 것도 줄에 선다. 저마다 기다리게 하면, 다 읽는 순간에 누른 것이 먼저 누른 것을 앞지른다.
        scope.launch(io) {
            loading.join()
            for (order in orders) order()
        }
    }

    // ---- 엔진이 보는 것 ----

    override fun available(task: ModelTask): Flow<List<InstalledModel>> = state.filterNotNull().map { all ->
        all.filter { it.spec.id.task == task && it.spec.isUsable }
            .mapNotNull(ModelStatus::installed)
            .sortedBy { it.id != DEFAULT_TRANSCRIPTION_MODEL }
    }.distinctUntilChanged()

    override suspend fun find(id: ModelId): InstalledModel? = withContext(io) { store.installed(catalog.find(id)) }

    // ---- 사용자가 하는 것 ----

    override fun download(id: ModelId, wifiOnly: Boolean) = inOrder {
        val request = InstallRequest.Download(id, wifiOnly)
        // 이미 그렇게 받고 있으면 끊었다 잇지 않는다. 기다리는 것은 다시 맡겨 바로 해 보게 한다. 확인하는 것은 받을 것이 없다.
        val isUnderWay = state.value?.any {
            it.spec.id == id && (it.activity is InstallActivity.Verifying || it.request == request && it.activity is InstallActivity.Receiving)
        }
        if (isUnderWay != true) place(request)
    }

    override suspend fun shortageFor(ids: Collection<ModelId>): Long = withContext(io) {
        val waiting = ids.map(catalog::find).filter { store.installed(it)?.sha256 != it.file.sha256 }
        space.shortageFor(waiting.sumOf { it.file.size - store.takenLength(it) })
    }

    /**
     * 고른 파일을 크기로 알아보고 설치한다.
     *
     * @return 이 앱이 쓰는 모델이 아니거나 읽을 수 없는 파일의 이름
     */
    suspend fun installFiles(uris: List<String>): List<String> = withContext(io) {
        uris.mapNotNull { uri ->
            val picked = try {
                files.describe(uri)
            } catch (_: IOException) {
                return@mapNotNull uri.substringAfterLast('/')
            }
            val spec = picked.size?.let(catalog::matching)?.takeIf(ModelSpec::isUsable) ?: return@mapNotNull picked.name
            files.hold(uri)
            inOrder { place(InstallRequest.LocalFile(spec.id, uri)) }
            null
        }
    }

    private fun inOrder(action: () -> Unit) {
        orders.trySend(action)
    }

    /** [inOrder] 안에서 부른다. */
    private fun place(request: InstallRequest) {
        val spec = catalog.find(request.id)
        store.saveProblem(spec, null)
        // 맡기기 전에 적는다. 작업은 맡기자마자 돌 수 있어, 나중에 적으면 그쪽이 알린 것을 덮는다.
        change(spec.id) { it.copy(activity = waiting(spec), request = request) }
        if (!jobs.start(request)) change(spec.id) { it.copy(activity = stopped(spec, problem = null), request = null) }
    }

    override fun pause(id: ModelId) = inOrder {
        jobs.cancel(id)
        change(id) { status ->
            when (val now = status.activity) {
                // 다 모은 것은 멈추지 않는다. 확인은 연결을 쓰지 않고, 급한 일이 없으면 몇 초에 끝난다.
                null, is InstallActivity.Verifying -> status.copy(request = null)
                else -> status.copy(activity = InstallActivity.Stopped(now.doneBytes, now.totalBytes, null), request = null)
            }
        }
    }

    override fun verify(id: ModelId) = inOrder { check(catalog.find(id)) }

    /**
     * 모은 것이나 설치한 것을 처음부터 끝까지 읽어 본다. 이미 하고 있거나 때를 기다리고 있으면 그것을 돌려준다.
     *
     * 파일을 가장 빠르게 읽으며 코어 하나를 다 쓰므로 급한 일에 비켜 준다. 읽는 중에 생기면 멈췄다가, 끝나면 처음부터 다시 읽는다.
     * 시스템의 작업이 아니라 앱이 한다. 몇 시간을 기다릴 수도 있어 작업의 시간이나 연결 조건에 매이면 안 되고, 급한 일은 앱을 살려 둔다.
     * 그래도 앱이 죽으면 다시 떴을 때 한다. 다 모인 것은 디스크를 보면 알고, 설치한 것은 표시를 남긴다.
     */
    private fun check(spec: ModelSpec): Deferred<InstallResult> =
        checkNotNull(checks.compute(spec.id) { _, running -> running?.takeIf(Job::isActive) ?: scope.async(io) { checkWhenFree(spec) } })

    /** 기다리는 동안 자물쇠를 쥐지 않아 그사이에 지울 수 있다. 상태는 자물쇠를 쥐고 바꿔, 지운 뒤에 늦게 덮지 않는다. */
    private suspend fun checkWhenFree(spec: ModelSpec): InstallResult {
        val lock = locks.getValue(spec.id)
        lock.withLock {
            val isNew = hasNew(spec) ?: return InstallResult.Installed
            if (!isNew) store.saveDoubt(spec, true)
        }
        return yieldingTo(
            urgent.isRunning,
            onWait = {
                lock.withLock {
                    currentCoroutineContext().ensureActive()
                    if (hasNew(spec) != null) show(spec.id, held(spec))
                }
            },
        ) { lock.withLock { inspect(spec) } }
    }

    /** 읽어 볼 것이 새로 모은 것인지, 설치한 것인지. 없으면 null. 전에 설치한 판은 블록 해시가 없어, 새 판을 받는 것이 복구다. */
    private fun hasNew(spec: ModelSpec): Boolean? = when {
        store.needsReading(spec) -> true
        store.isCurrent(spec) -> false
        else -> null
    }

    private suspend fun inspect(spec: ModelSpec): InstallResult {
        val isNew = hasNew(spec)
        // 기다리는 사이에 지웠으면 읽을 것이 없다.
        val problem = if (isNew == null) null else installer.inspect(spec) { show(spec.id, it) }
        // 결과를 보고 곧바로 다시 부탁할 수 있다. 그때 지나간 결과를 돌려주지 않게, 알리기 전에 뺀다.
        checks -= spec.id
        store.saveProblem(spec, problem)
        if (problem == null) {
            publish(if (isNew == true) ModelStatus(spec, store.installed(spec), activity = null) else read(spec))
            return InstallResult.Installed
        }
        // 부탁은 그대로 둔다. 작업이 돌고 있으면 틀린 블록을 이어서 받는다.
        change(spec.id) { it.copy(installed = store.installed(spec), activity = stopped(spec, problem)) }
        return InstallResult.Failed(problem)
    }

    /** 설치한 것과 받다 만 것을 모두 지운다. */
    fun remove(id: ModelId) = inOrder {
        jobs.cancel(id)
        checks[id]?.cancel()
        exclusively(id) { store.remove(id) }
    }

    /** 받다 만 것만 지운다. 전에 설치한 판이 있으면 남는다. */
    fun discardPartial(id: ModelId) = inOrder {
        jobs.cancel(id)
        checks[id]?.cancel()
        exclusively(id) { store.discardPartial(it) }
    }

    override suspend fun availableSpace(): Long = withContext(io) { space.available() }

    /** 받다 만 것까지 모델이 차지한 자리. */
    suspend fun usedSpace(): Long = withContext(io) { store.usedBytes() }

    private fun exclusively(id: ModelId, action: (ModelSpec) -> Unit) {
        val spec = catalog.find(id)
        scope.launch(io) {
            loading.join()
            locks.getValue(id).withLock {
                action(spec)
                publish(read(spec))
            }
        }
    }

    // ---- 시스템의 작업이 하는 것 ----

    /**
     * 부탁받은 설치를 끝까지 한다. 취소되면 받은 데까지 남기고 멈춘다.
     *
     * @param connect 시스템이 정해 준 네트워크로 연결을 연다
     */
    suspend fun run(request: InstallRequest, connect: (URL) -> HttpURLConnection): InstallResult = withContext(io) {
        loading.join()
        val spec = catalog.find(request.id)
        repeat(ROUNDS) {
            collect(request, spec, connect)?.let { return@withContext it }
            // 작업을 쥐고 기다려야 시스템이 앱을 재우지 않는다. 급한 일이 있으면 언제 끝날지 몰라 작업을 놓는다.
            val checking = check(spec)
            val result = untilUrgent(urgent.isRunning) { checking.await() } ?: InstallResult.Postponed
            // 틀린 블록이 드러났으면 그것만 다시 받는다.
            if ((result as? InstallResult.Failed)?.problem?.kind == InstallProblem.Kind.DAMAGED) return@repeat
            finish(request)
            // 기다리던 확인에 다시 맡긴 것이면 아직 「곧 시작한다」고 적혀 있다.
            change(spec.id) {
                val isUntold = result == InstallResult.Postponed && it.activity is InstallActivity.Waiting
                it.copy(activity = if (isUntold) held(spec) else it.activity, request = null)
            }
            return@withContext result
        }
        // 맞는 블록을 거듭 적어도 다시 읽으면 다르다.
        locks.getValue(spec.id).withLock { fail(request, spec, InstallProblem(InstallProblem.Kind.STORAGE_FAILED)) }
    }

    /** 빠진 블록을 모두 채운다. 다 모았으면 null, 더 할 수 없으면 작업을 끝낼 모양. */
    private suspend fun collect(request: InstallRequest, spec: ModelSpec, connect: (URL) -> HttpURLConnection): InstallResult? =
        locks.getValue(spec.id).withLock {
            if (isDone(request, spec)) {
                finish(request)
                publish(ModelStatus(spec, store.installed(spec), activity = null))
                return InstallResult.Installed
            }
            if (store.needsReading(spec)) return null
            try {
                val context = currentCoroutineContext()
                receiving(request, spec) {
                    installer.receive(spec, open(request, spec, connect)) { activity ->
                        // 멈추라고 한 뒤에 늦게 온 진행률이 「멈춤」을 덮지 않게 한다.
                        if (context.isActive) show(spec.id, activity)
                    }
                }
                null
            } catch (_: ConnectionLostException) {
                publish(read(spec))
                change(spec.id) { if (it.activity is InstallActivity.Waiting) it.copy(activity = waiting(spec, Why.RETRY)) else it }
                InstallResult.TryLater
            } catch (e: InstallFailure) {
                fail(request, spec, e.problem)
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    publish(read(spec))
                    if (request is InstallRequest.LocalFile && urgent.isRunning.first()) placeWhenFree(request)
                }
                // 다 모은 순간에 멈추면 확인할 사람이 없다.
                if (store.isCollected(spec)) check(spec)
                throw e
            }
        }

    /**
     * 비켜 주느라 기다리던 작업을 시스템이 거뒀으면 급한 일이 끝나자마자 다시 맡긴다. 파일에서 옮기는 작업은 시간 제한이 있어 긴 녹음을
     * 다 기다리지 못하고, 한번 거둬지면 시스템은 급하지 않은 일로 보아 다시 띄우기를 한참 미룬다. 그사이에 멈추거나 지웠으면 그만둔다.
     */
    private fun placeWhenFree(request: InstallRequest) = scope.launch(io) {
        urgent.isRunning.first { !it }
        inOrder {
            val isStillWaiting = state.value.orEmpty().any { it.request == request && (it.activity as? InstallActivity.Waiting)?.why == Why.START }
            if (isStillWaiting) place(request)
        }
    }

    private fun fail(request: InstallRequest, spec: ModelSpec, problem: InstallProblem): InstallResult {
        store.saveProblem(spec, problem)
        finish(request)
        publish(ModelStatus(spec, store.installed(spec), stopped(spec, problem)))
        return InstallResult.Failed(problem)
    }

    /**
     * 받아도 될 때를 기다렸다가 [receive] 를 한다. 도중에 비켜 주면 취소하고, 다시 때가 되면 또 부른다.
     *
     * 내려받기는 제 차례만 기다린다. 급한 일이 있어도 멈추지 않고 천천히 받는다([ModelInstaller]). 멈추면 긴 녹음이 끝난 뒤에야
     * 받기 시작한다. 고른 파일에서 옮기는 것은 연결을 쓰지 않아 차례를 기다리지 않지만, 옮길 파일은 이미 휴대폰에 있어 급할 것이
     * 없으므로 확인처럼 비켜 준다.
     */
    private suspend fun receiving(request: InstallRequest, spec: ModelSpec, receive: suspend () -> Unit) = when (request) {
        is InstallRequest.Download ->
            turns.take(spec.id.isOptional, onWait = { show(spec.id, waiting(spec, Why.TURN)) }, receive)
        is InstallRequest.LocalFile ->
            yieldingTo(urgent.isRunning, onWait = { show(spec.id, waiting(spec, Why.YIELDING)) }, receive)
    }

    private fun open(request: InstallRequest, spec: ModelSpec, connect: (URL) -> HttpURLConnection): ByteSource {
        val source = when (request) {
            is InstallRequest.Download -> HttpByteSource(
                URL(origin.url + spec.downloadPath), spec.downloadSize, isSequential = spec.recipe == null, open = connect,
            )
            is InstallRequest.LocalFile -> try {
                FileByteSource(files.open(request.uri).channel)
            } catch (_: IOException) {
                throw InstallFailure(InstallProblem(InstallProblem.Kind.FILE_UNREADABLE))
            }
        }
        val recipe = spec.recipe?.takeIf { it.size == source.size } ?: return source
        return RebuiltByteSource.of(source, recipe)
    }

    /**
     * 이미 설치되어 할 일이 없는 부탁. 끝났다고 시스템에 알리기 전에 앱이 죽었거나, 확인하는 사이에 작업만 거둬지면 남아 있을 수 있다.
     * 설치한 것이 온전한지 의심하는 중에 고른 파일은 그것을 갈려는 것이라 새로 옮긴다.
     */
    private fun isDone(request: InstallRequest, spec: ModelSpec) =
        store.isCurrent(spec) && (request is InstallRequest.Download || !store.isInDoubt(spec))

    private fun finish(request: InstallRequest) {
        if (request is InstallRequest.LocalFile) files.release(request.uri)
    }

    // ---- 상태 ----

    private fun stopped(spec: ModelSpec, problem: InstallProblem?) =
        InstallActivity.Stopped(store.partial(spec)?.goodBytes ?: 0, spec.file.size, problem)

    private fun held(spec: ModelSpec) = InstallActivity.Verifying(0, spec.file.size, isYielding = true)

    private fun waiting(spec: ModelSpec, why: Why = Why.START) =
        InstallActivity.Waiting(store.partial(spec)?.goodBytes ?: 0, spec.file.size, why)

    private fun read(spec: ModelSpec): ModelStatus {
        val partial = store.partial(spec)
        val request = jobs.scheduled(spec.id)?.takeUnless { isDone(it, spec) }
        val activity = when {
            request != null -> waiting(spec)
            // 멈춘 것이 아니다. 다 모은 것은 [check] 가 알아서 확인한다.
            partial?.goodBytes == spec.file.size && partial.problem == null -> InstallActivity.Verifying(0, spec.file.size)
            partial != null -> InstallActivity.Stopped(partial.goodBytes, spec.file.size, partial.problem)
            else -> null
        }
        return ModelStatus(spec, store.installed(spec), activity, request)
    }

    private fun publish(status: ModelStatus) = change(status.spec.id) { status }

    private fun show(id: ModelId, activity: InstallActivity) = change(id) { it.copy(activity = activity) }

    private fun change(id: ModelId, change: (ModelStatus) -> ModelStatus) =
        state.update { all -> all?.map { if (it.spec.id == id) change(it) else it } }

    private companion object {
        /** 모으고 확인하기를 되풀이하는 횟수. 잃은 기록을 되살리느라 읽는 한 번까지 넣어, 틀린 블록을 한 번은 다시 받는다. */
        const val ROUNDS = 3
    }
}
