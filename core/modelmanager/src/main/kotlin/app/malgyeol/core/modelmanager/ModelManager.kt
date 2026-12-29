package app.malgyeol.core.modelmanager

import app.malgyeol.core.modelmanager.catalog.DEFAULT_TRANSCRIPTION_MODEL
import app.malgyeol.core.modelmanager.catalog.ModelCatalog
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelSpec
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.core.modelmanager.files.ModelStore
import app.malgyeol.core.modelmanager.install.ConnectionLostException
import app.malgyeol.core.modelmanager.install.InstallFailure
import app.malgyeol.core.modelmanager.install.ModelInstaller
import app.malgyeol.core.modelmanager.install.ModelSpace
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
) : InstalledModels {
    private val state = MutableStateFlow<List<ModelStatus>?>(null)

    /** 디스크를 다 읽기 전에는 null. */
    val statuses: StateFlow<List<ModelStatus>?> = state.asStateFlow()

    /** 한 모델의 파일은 한 번에 한 곳에서만 만진다. */
    private val locks = ModelId.entries.associateWith { Mutex() }

    private val loading = scope.launch(io) { state.value = catalog.models.map(::read) }

    // ---- 엔진이 보는 것 ----

    override fun available(task: ModelTask): Flow<List<InstalledModel>> = state.filterNotNull().map { all ->
        all.mapNotNull(ModelStatus::installed)
            .filter { it.id.task == task && it.id.isUsable }
            .sortedBy { it.id != DEFAULT_TRANSCRIPTION_MODEL }
    }.distinctUntilChanged()

    override suspend fun find(id: ModelId): InstalledModel? = withContext(io) { store.installed(catalog.find(id)) }

    // ---- 사용자가 하는 것 ----

    fun download(id: ModelId, wifiOnly: Boolean) = enqueue(InstallRequest.Download(id, wifiOnly))

    /** 받고 있거나 기다리는 내려받기에 바뀐 네트워크 조건을 건다. 받은 것은 그대로 이어진다. */
    fun useWifiOnly(wifiOnly: Boolean) = catalog.models.forEach {
        if (jobs.scheduled(it.id) is InstallRequest.Download) download(it.id, wifiOnly)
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
            enqueue(InstallRequest.LocalFile(spec.id, uri))
            null
        }
    }

    private fun enqueue(request: InstallRequest) {
        val spec = catalog.find(request.id)
        scope.launch(io) {
            loading.join()
            store.saveProblem(spec, null)
            val done = store.partial(spec)?.goodBytes ?: 0
            if (jobs.start(request)) {
                // 작업이 벌써 돌기 시작했으면 그쪽이 알린 것을 덮지 않는다.
                show(spec.id) { if (it == null || it is InstallActivity.Stopped) InstallActivity.Waiting(done, spec.file.size) else it }
            } else {
                show(spec.id) { stopped(spec, problem = null) }
            }
        }
    }

    fun pause(id: ModelId) {
        jobs.cancel(id)
        show(id) { it?.let { now -> InstallActivity.Stopped(now.doneBytes, now.totalBytes, null) } }
    }

    override fun verify(id: ModelId) = exclusively(id) { spec ->
        val model = store.installed(spec) ?: return@exclusively
        // 전에 설치한 판은 블록 해시가 없다. 새 판을 받는 것이 복구다.
        if (model.sha256 != spec.file.sha256) return@exclusively
        var checked = 0L
        show(id) { InstallActivity.Verifying(0, spec.file.size) }
        val result = try {
            store.check(model, spec.file) { bytes ->
                checked += bytes
                show(id) { InstallActivity.Verifying(checked, spec.file.size) }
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
    fun remove(id: ModelId) {
        jobs.cancel(id)
        exclusively(id) { store.remove(id) }
    }

    /** 받다 만 것만 지운다. 전에 설치한 판이 있으면 남는다. */
    fun discardPartial(id: ModelId) {
        jobs.cancel(id)
        exclusively(id) { store.discardPartial(it) }
    }

    suspend fun availableSpace(): Long = withContext(io) { space.available() }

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
                val model = installer.install(spec, open(request, spec, connect)) { activity ->
                    // 멈추라고 한 뒤에 늦게 온 진행률이 「멈춤」을 덮지 않게 한다.
                    if (context.isActive) show(spec.id) { activity }
                }
                finish(request)
                publish(ModelStatus(spec, model, activity = null))
                InstallResult.Installed
            } catch (_: ConnectionLostException) {
                publish(read(spec))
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

    private fun read(spec: ModelSpec): ModelStatus {
        val partial = store.partial(spec)
        val done = partial?.goodBytes ?: 0
        val activity = when {
            jobs.scheduled(spec.id) != null -> InstallActivity.Waiting(done, spec.file.size)
            partial != null -> InstallActivity.Stopped(done, spec.file.size, partial.problem)
            else -> null
        }
        return ModelStatus(spec, store.installed(spec), activity)
    }

    private fun publish(status: ModelStatus) = state.update { all -> all?.map { if (it.spec.id == status.spec.id) status else it } }

    private fun show(id: ModelId, change: (InstallActivity?) -> InstallActivity?) = state.update { all ->
        all?.map { if (it.spec.id == id) it.copy(activity = change(it.activity)) else it }
    }
}
