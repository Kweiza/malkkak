package app.malgyeol.core.importer

import android.database.SQLException
import android.net.Uri
import android.util.Log
import app.malgyeol.core.audio.capture.StorageProbe
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.withoutMessage
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext

/**
 * 가져올 파일의 줄. 한 번에 하나씩 한다. 메인 스레드에서만 부른다.
 *
 * 줄은 메모리에만 있다. 다른 앱이 건넨 파일은 앱이 죽으면 읽을 권한도 사라지므로 이어서 할 수 없다.
 * 대신 못 가져온 파일의 이름을 다음 실행 때 [interrupted] 로 알린다.
 */
@Singleton
class ImportQueue @Inject internal constructor(
    private val importer: RecordingImporter,
    private val sources: SourceFiles,
    private val staging: ImportStaging,
    private val storage: StorageProbe,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val _items = MutableStateFlow<List<ImportItem>>(emptyList())
    val items: StateFlow<List<ImportItem>> = _items.asStateFlow()

    private val _interrupted = MutableStateFlow<List<String>>(emptyList())

    /** 앱이 꺼져서 끝내지 못한 파일의 이름. */
    val interrupted: StateFlow<List<String>> = _interrupted.asStateFlow()

    private val waiting = ArrayDeque<ImportRequest>()
    private var current: Pair<String, Job>? = null

    /** 앱을 켤 때 한 번 부른다. 이번 실행에서 시작한 것은 건드리지 않는다. */
    suspend fun clearLeftovers() {
        _interrupted.value = withContext(io) { staging.clearLeftovers() }
    }

    fun acknowledgeInterrupted() {
        _interrupted.value = emptyList()
    }

    internal suspend fun add(uris: List<Uri>, folderId: Long?) {
        for (uri in uris) {
            val id = UUID.randomUUID().toString()
            val request = withContext(io) { ImportRequest(id, uri, sources.describe(uri), folderId) }
            val problem = prepare(request)
            _items.update { it + ImportItem(id, request.info.name, problem ?: ImportStatus.Waiting) }
            if (problem == null) waiting += request
        }
    }

    private suspend fun prepare(request: ImportRequest): ImportStatus.Failed? = try {
        withContext(io) { staging.create(request.id, request.info.name) }
        null
    } catch (e: IOException) {
        failure(request.id, e)
    }

    /** 줄이 빌 때까지 가져온다. */
    internal suspend fun drain() {
        while (true) {
            val request = waiting.removeFirstOrNull() ?: return
            val status = run(request)
            withContext(io) { staging.remove(request.id) }
            // 사용자가 그만둔 것은 결과를 남기지 않는다.
            if (status == null) forget(request.id) else show(request.id, status)
        }
    }

    /** 사용자가 이 파일을 그만두면 null. */
    private suspend fun run(request: ImportRequest): ImportStatus? = supervisorScope {
        show(request.id, ImportStatus.Working(0, null))
        val work = async { importer.import(request) { show(request.id, it) } }
        current = request.id to work
        try {
            work.await()
        } catch (e: CancellationException) {
            ensureActive() // 줄 전체가 멈춘 것이면 여기서 나간다.
            null
        } catch (e: IOException) {
            failure(request.id, e)
        } catch (e: SQLException) {
            failure(request.id, e)
        } finally {
            current = null
        }
    }

    private fun failure(id: String, cause: Exception): ImportStatus.Failed {
        Log.w(TAG, "가져오지 못했다: $id ${cause.withoutMessage()}")
        val problem = when {
            cause is ImportException -> cause.problem
            !SpaceGuard(storage).hasRoomFor(0) -> ImportProblem.NO_SPACE
            else -> ImportProblem.NOT_SAVED
        }
        return ImportStatus.Failed(problem)
    }

    /** 기다리거나 하고 있는 파일을 그만둔다. 끝난 것이면 목록에서 치운다. */
    fun cancel(id: String) {
        val running = current
        if (running?.first == id) return running.second.cancel()
        if (waiting.removeAll { it.id == id }) staging.remove(id)
        forget(id)
    }

    fun cancelAll() {
        _items.value.filterNot(ImportItem::isSettled).forEach { cancel(it.id) }
    }

    /** 결과를 다 봤다. */
    fun dismissSettled() = _items.update { items -> items.filterNot(ImportItem::isSettled) }

    /** 남은 것을 모두 [problem] 으로 끝맺는다. [drain] 이 돌고 있으면 그것을 먼저 멈춘 뒤에 부른다. */
    internal fun abort(problem: ImportProblem) {
        waiting.clear()
        _items.value.filterNot(ImportItem::isSettled).map { it.id }.forEach { id ->
            staging.remove(id)
            show(id, ImportStatus.Failed(problem))
        }
    }

    /** 끝맺은 것은 바꾸지 않는다. 줄이 통째로 멈춘 뒤에도 풀던 스레드가 마지막 진행을 알려 올 수 있다. */
    private fun show(id: String, status: ImportStatus) =
        _items.update { items -> items.map { if (it.id == id && !it.isSettled) it.copy(status = status) else it } }

    private fun forget(id: String) = _items.update { items -> items.filterNot { it.id == id } }

    private companion object {
        const val TAG = "Import"
    }
}
