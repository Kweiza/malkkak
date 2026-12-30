package app.malgyeol.core.modelmanager

import app.malgyeol.core.common.URGENT_BYTES_PER_SECOND
import app.malgyeol.core.common.UrgentWork
import app.malgyeol.core.modelmanager.catalog.FilePart
import app.malgyeol.core.modelmanager.catalog.ModelCatalog
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelSpec
import app.malgyeol.core.modelmanager.catalog.PinnedFile
import app.malgyeol.core.modelmanager.files.ModelStore
import app.malgyeol.core.modelmanager.files.PartialFile
import app.malgyeol.core.modelmanager.install.ModelInstaller
import app.malgyeol.core.modelmanager.install.ModelSpace
import app.malgyeol.core.modelmanager.source.LocalFiles
import app.malgyeol.core.modelmanager.source.PickedFile
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import okio.BufferedSink

internal const val BLOCK = 64 * 1024

/** 마지막 블록이 짧은 열 블록짜리 모델. */
internal fun modelBytes(seed: Int = 1): ByteArray = Random(seed).nextBytes(BLOCK * 9 + 1234)

internal fun pinned(bytes: ByteArray, name: String = "model.gguf") = PinnedFile(
    name, bytes.size.toLong(), PartialFile.sha256(bytes, bytes.size), BLOCK,
    bytes.toList().chunked(BLOCK).joinToString("") { PartialFile.sha256(it.toByteArray(), it.size) },
)

internal fun spec(bytes: ByteArray, id: ModelId = ModelId.ASR_Q8, revision: String = "r1") =
    ModelSpec(id, "someone/model", revision, "Apache-2.0", "Q8_0", pinned(bytes))

/** 같은 내용을 엔진이 읽는 세 파일로 나눠 두는 모델. 작은 파일이 앞에 있고, 나뉘는 자리는 블록의 경계와 어긋난다. */
internal fun splitSpec(bytes: ByteArray, id: ModelId = ModelId.NPU_ENCODER) = ModelSpec(
    id, "someone/encoder", "r1", "Apache-2.0", "W8", pinned(bytes, "bundle.bin"),
    parts = listOf(FilePart("part0_ctx.onnx", 961), FilePart("part0_ctx_qnn.bin", BLOCK * 5L), FilePart("part1_ctx.onnx", bytes.size - 961 - BLOCK * 5L)),
)

internal fun ByteArray.flipped(at: Int): ByteArray = copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }

/** 고장을 낼 수 있는 모델 서버. 청한 자리를 모두 적어 둔다. */
internal class ModelServer(var content: ByteArray) : AutoCloseable {
    private val server = MockWebServer()
    val rangeStarts = ConcurrentLinkedQueue<Long>()
    val userAgents = ConcurrentLinkedQueue<String>()

    /** 청한 바이트의 합. 끊거나 버린 몫도 든다. */
    val askedBytes = AtomicLong()

    /** 응답을 만들고 나서 손댈 기회. 몇 번째 요청인지(0부터)와 시작 자리를 준다. */
    @Volatile var fault: MockResponse.Builder.(index: Int, start: Long) -> Unit = { _, _ -> }

    /** 요청 번호에 따라 다른 내용을 준다. */
    @Volatile var contentFor: (index: Int) -> ByteArray = { content }

    val origin: ModelOrigin

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val (start, last) = checkNotNull(request.headers["Range"]).removePrefix("bytes=").split('-').map(String::toLong)
                val index = rangeStarts.size
                rangeStarts += start
                userAgents += request.headers["User-Agent"].orEmpty()
                val bytes = contentFor(index)
                val length = (minOf(last + 1, bytes.size.toLong()) - start).toInt()
                askedBytes.addAndGet(length.toLong())
                return MockResponse.Builder().code(HttpURLConnection.HTTP_PARTIAL)
                    .addHeader("Content-Range", "bytes $start-${start + length - 1}/${bytes.size}")
                    .body(Buffer().write(bytes, start.toInt(), length))
                    .apply { fault(index, start) }
                    .build()
            }
        }
        server.start()
        origin = ModelOrigin(server.url("/").toString())
    }

    /**
     * 첫 응답은 반쯤부터 몹시 느려진다. 다른 것을 누르기 전에 다 받아지는 일이 없다.
     * 아주 멎게 하지 않는 것은, PC 의 `HttpURLConnection` 은 Android 와 달리 막힌 읽기를 다른 스레드가 끊지 못해서다.
     */
    fun crawlAfterHalf() {
        fault = { index, start ->
            if (index == 0) body(object : MockResponseBody {
                override val contentLength = content.size - start
                override fun writeTo(sink: BufferedSink) {
                    var at = start.toInt()
                    while (at < content.size) {
                        val count = if (at < content.size / 2) content.size / 2 - at else minOf(CRAWL_BYTES, content.size - at)
                        sink.write(content, at, count).flush()
                        at += count
                        Thread.sleep(10)
                    }
                }
            })
        }
    }

    override fun close() = server.close()

    private companion object {
        /** 나머지 반을 다 보내는 데 40초가 넘게 걸린다. */
        const val CRAWL_BYTES = 64
    }
}

internal class FakeSpace(@Volatile var free: Long = Long.MAX_VALUE / 2) : ModelSpace {
    override fun available() = free
    override fun allocate(file: RandomAccessFile, size: Long) = file.setLength(size)
}

/** 파일 경로를 그대로 주소로 쓴다. */
internal class FakeFiles : LocalFiles {
    val held: MutableSet<String> = ConcurrentHashMap.newKeySet()
    override fun describe(uri: String): PickedFile = File(uri).let {
        if (it.exists()) PickedFile(it.name, it.length()) else throw IOException("없다")
    }
    override fun open(uri: String): FileInputStream = File(uri).inputStream()
    override fun hold(uri: String) { held += uri }
    override fun release(uri: String) { held -= uri }
}

/** 시스템의 작업 목록을 흉내 낸다. [die] 는 프로세스가 죽은 것이고, 맡긴 일은 목록에 남는다. */
internal class FakeJobs : InstallJobs {
    val scheduled = ConcurrentHashMap<ModelId, InstallRequest>()
    /** 맡기고(부탁) 거둔(null) 차례. */
    val calls = CopyOnWriteArrayList<InstallRequest?>()
    val results = Channel<InstallResult>(Channel.UNLIMITED)
    private val running = ConcurrentHashMap<ModelId, Job>()
    private var process = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var manager: ModelManager

    override fun start(request: InstallRequest): Boolean {
        calls += request
        scheduled[request.id] = request
        execute(request)
        return true
    }

    fun execute(request: InstallRequest) {
        running.remove(request.id)?.cancel()
        running[request.id] = process.launch {
            val result = manager.run(request) { it.openConnection() as HttpURLConnection }
            if (result != InstallResult.TryLater) scheduled -= request.id
            results.send(result)
        }
    }

    /** 시스템이 돌던 작업을 거둔다. 맡긴 일은 목록에 남지만 언제 다시 띄울지는 모른다. */
    fun stop(id: ModelId) {
        running.remove(id)?.cancel()
    }

    override fun cancel(id: ModelId) {
        calls += null
        scheduled -= id
        running.remove(id)?.cancel()
    }

    override fun scheduled(id: ModelId) = scheduled[id]

    fun die() {
        process.cancel()
        process = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/** 앱 한 벌. [restart] 는 같은 디스크로 다시 뜬 앱이다. */
internal class TestApp(
    val root: File,
    vararg specs: ModelSpec,
    origin: ModelOrigin = ModelOrigin("http://unused.invalid/"),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val urgentBytesPerSecond: Long = URGENT_BYTES_PER_SECOND,
) : AutoCloseable {
    val space = FakeSpace()
    val files = FakeFiles()
    val jobs = FakeJobs()

    /** 녹음처럼 모델을 읽는 일보다 급한 일이 있는가. */
    val isUrgent = MutableStateFlow(false)
    private val urgent = UrgentWork(isUrgent)
    var catalog = ModelCatalog(specs.toList())
    var origin = origin

    /** 진행률은 0.2초에 한 번만 온다. 시계를 빨리 돌리면 받을 때마다 온다. */
    @Volatile var nanoTime: () -> Long = System::nanoTime
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var manager: ModelManager
        private set

    init {
        boot()
    }

    private fun boot() {
        val store = ModelStore(root)
        val installer = ModelInstaller(store, space, urgent, urgentBytesPerSecond, retryDelaysMillis = listOf(1, 1, 1), nanoTime = { nanoTime() })
        manager = ModelManager(catalog, store, installer, space, files, jobs, origin, urgent, scope, io)
        jobs.manager = manager
    }

    fun restart() {
        jobs.die()
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        boot()
    }

    suspend fun await(id: ModelId = catalog.models.first().id, condition: (ModelStatus) -> Boolean): ModelStatus =
        withTimeout(20.seconds) {
            manager.statuses.first { all -> all?.any { it.spec.id == id && condition(it) } == true }!!.first { it.spec.id == id }
        }

    /** 맡긴 설치가 한 번 끝날 때까지 기다린다. */
    suspend fun awaitResult(): InstallResult = withTimeout(20.seconds) { jobs.results.receive() }

    suspend fun awaitInstalled(id: ModelId = catalog.models.first().id) =
        checkNotNull(await(id) { it.installed != null && it.activity == null && !it.hasUpdate }.installed)

    suspend fun awaitProblem(): InstallProblem =
        checkNotNull((await { (it.activity as? InstallActivity.Stopped)?.problem != null }.activity as InstallActivity.Stopped).problem)

    fun find(name: String): File? = root.walk().firstOrNull { it.name == name }

    override fun close() {
        jobs.die()
        scope.cancel()
    }
}

/** 바쁜 기기처럼 일마다 3ms 까지 늦게 시작한다. 좁은 틈의 경합이 몇 번 만에 드러난다. */
internal class LateDispatcher : CoroutineDispatcher(), AutoCloseable {
    private val threads = Executors.newScheduledThreadPool(8)

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        threads.schedule(block, Random.nextLong(3_000), TimeUnit.MICROSECONDS)
    }

    override fun close() { threads.shutdownNow() }
}

/** 맡은 일을 시험이 돌리라고 할 때만 돌린다. */
internal class HandDispatcher : CoroutineDispatcher() {
    private val tasks = ArrayDeque<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) { tasks += block }

    fun runAll() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }

    fun runAllButFirst() { while (tasks.size > 1) tasks.removeAt(1).run() }
}
