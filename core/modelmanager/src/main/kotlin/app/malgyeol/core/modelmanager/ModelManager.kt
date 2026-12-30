package app.malgyeol.core.modelmanager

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
import app.malgyeol.core.modelmanager.source.ByteSource
import app.malgyeol.core.modelmanager.source.FileByteSource
import app.malgyeol.core.modelmanager.source.HttpByteSource
import app.malgyeol.core.modelmanager.source.LocalFiles
import app.malgyeol.core.modelmanager.source.RebuiltByteSource
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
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
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) : InstalledModels, ModelDownloads {
    private val state = MutableStateFlow<List<ModelStatus>?>(null)

    override val statuses: StateFlow<List<ModelStatus>?> = state.asStateFlow()

    /** 한 모델의 파일은 한 번에 한 곳에서만 만진다. */
    private val locks = ModelId.entries.associateWith { Mutex() }

    private val turns = DownloadTurns()

    private val loading = scope.launch(io) { state.value = catalog.models.map(::read) }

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
        all.mapNotNull(ModelStatus::installed)
            .filter { it.id.task == task && it.id.isUsable }
            .sortedBy { it.id != DEFAULT_TRANSCRIPTION_MODEL }
    }.distinctUntilChanged()

    override suspend fun find(id: ModelId): InstalledModel? = withContext(io) { store.installed(catalog.find(id)) }

    // ---- 사용자가 하는 것 ----

    override fun download(id: ModelId, wifiOnly: Boolean) = inOrder {
        val request = InstallRequest.Download(id, wifiOnly)
        // 이미 그렇게 받고 있으면 끊었다 잇지 않는다. 기다리는 것은 다시 맡겨 바로 해 보게 한다.
        val isUnderWay = state.value?.any { it.request == request && it.isInProgress && it.activity !is InstallActivity.Waiting }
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
            val spec = picked.size?.let(catalog::matching)?.takeIf { it.id.isUsable } ?: return@mapNotNull picked.name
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
            status.copy(activity = status.activity?.let { InstallActivity.Stopped(it.doneBytes, it.totalBytes, null) }, request = null)
        }
    }

    override fun verify(id: ModelId) = exclusively(id) { spec ->
        val model = store.installed(spec) ?: return@exclusively
        // 전에 설치한 판은 블록 해시가 없다. 새 판을 받는 것이 복구다.
        if (model.sha256 != spec.file.sha256) return@exclusively
        var checked = 0L
        show(id, InstallActivity.Verifying(0, spec.file.size))
        val result = try {
            store.check(spec) { bytes ->
                checked += bytes
                show(id, InstallActivity.Verifying(checked, spec.file.size))
            }
        } catch (_: IOException) {
            store.withdraw(spec, good = null)
            store.saveProblem(spec, InstallProblem(InstallProblem.Kind.STORAGE_FAILED))
            return@exclusively
        }
        if (result.sha256 != spec.file.sha256) {
            store.withdraw(spec, result.goodBlocks)
            val wrong = spec.file.blockCount - result.goodBlocks.cardinality()
            store.saveProblem(spec, InstallProblem(InstallProblem.Kind.DAMAGED, wrong.toLong()))
        }
    }

    /** 설치한 것과 받다 만 것을 모두 지운다. */
    fun remove(id: ModelId) = inOrder {
        jobs.cancel(id)
        exclusively(id) { store.remove(id) }
    }

    /** 받다 만 것만 지운다. 전에 설치한 판이 있으면 남는다. */
    fun discardPartial(id: ModelId) = inOrder {
        jobs.cancel(id)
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
        locks.getValue(spec.id).withLock {
            try {
                val context = currentCoroutineContext()
                val install = suspend {
                    installer.install(spec, open(request, spec, connect)) { activity ->
                        // 멈추라고 한 뒤에 늦게 온 진행률이 「멈춤」을 덮지 않게 한다.
                        if (context.isActive) show(spec.id, activity)
                    }
                }
                val model = when (request) {
                    is InstallRequest.Download -> turns.take(spec.id.isOptional, onWait = { show(spec.id, waiting(spec, Why.TURN)) }) {
                        // 설치를 마친 뒤에 다시 불릴 수 있다. 끝났다고 시스템에 알리기 전에 앱이 죽었을 때가 그렇다.
                        store.installed(spec)?.takeIf { it.sha256 == spec.file.sha256 } ?: install()
                    }
                    // 파일에서 옮기는 것은 연결을 쓰지 않아 차례를 기다리지 않는다.
                    is InstallRequest.LocalFile -> install()
                }
                finish(request)
                publish(ModelStatus(spec, model, activity = null))
                InstallResult.Installed
            } catch (_: ConnectionLostException) {
                publish(read(spec))
                change(spec.id) { if (it.activity is InstallActivity.Waiting) it.copy(activity = waiting(spec, Why.RETRY)) else it }
                InstallResult.TryLater
            } catch (e: InstallFailure) {
                store.saveProblem(spec, e.problem)
                finish(request)
                publish(ModelStatus(spec, store.installed(spec), stopped(spec, e.problem)))
                InstallResult.Failed(e.problem)
            } catch (e: CancellationException) {
                withContext(NonCancellable) { publish(read(spec)) }
                throw e
            }
        }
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

    private fun finish(request: InstallRequest) {
        if (request is InstallRequest.LocalFile) files.release(request.uri)
    }

    // ---- 상태 ----

    private fun stopped(spec: ModelSpec, problem: InstallProblem?) =
        InstallActivity.Stopped(store.partial(spec)?.goodBytes ?: 0, spec.file.size, problem)

    private fun waiting(spec: ModelSpec, why: Why = Why.START) =
        InstallActivity.Waiting(store.partial(spec)?.goodBytes ?: 0, spec.file.size, why)

    private fun read(spec: ModelSpec): ModelStatus {
        val partial = store.partial(spec)
        val request = jobs.scheduled(spec.id)
        val activity = when {
            request != null -> waiting(spec)
            partial != null -> InstallActivity.Stopped(partial.goodBytes, spec.file.size, partial.problem)
            else -> null
        }
        return ModelStatus(spec, store.installed(spec), activity, request)
    }

    private fun publish(status: ModelStatus) = change(status.spec.id) { status }

    private fun show(id: ModelId, activity: InstallActivity) = change(id) { it.copy(activity = activity) }

    private fun change(id: ModelId, change: (ModelStatus) -> ModelStatus) =
        state.update { all -> all?.map { if (it.spec.id == id) change(it) else it } }
}
