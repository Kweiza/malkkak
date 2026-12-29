package app.malgyeol.core.modelmanager.install

import app.malgyeol.core.common.ROOM_FOR_RECORDING_BYTES
import app.malgyeol.core.modelmanager.InstallActivity
import app.malgyeol.core.modelmanager.InstallProblem
import app.malgyeol.core.modelmanager.InstallProblem.Kind
import app.malgyeol.core.modelmanager.InstalledModel
import app.malgyeol.core.modelmanager.catalog.ModelSpec
import app.malgyeol.core.modelmanager.files.ModelStore
import app.malgyeol.core.modelmanager.files.PartialFile
import app.malgyeol.core.modelmanager.source.ByteSource
import app.malgyeol.core.modelmanager.source.ServerMismatchException
import app.malgyeol.core.modelmanager.source.ServerRefusedException
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** 사람이 무언가 해야 다시 나아갈 수 있다. */
internal class InstallFailure(val problem: InstallProblem) : Exception(problem.toString())

/** 연결이 자꾸 끊긴다. 받은 것은 그대로 있으니 나중에 이어서 한다. */
internal class ConnectionLostException(cause: IOException) : IOException(cause)

/**
 * 모델 하나를 끝까지 설치한다.
 *
 * 블록마다 해시를 확인한 것만 적고, 다 모이면 디스크에서 다시 읽어 전체 해시를 확인한 뒤에야 설치된 것으로 친다.
 * 어디서 멈추든 확인한 블록은 남는다. 블로킹 호출을 하므로 IO 디스패처에서 부른다.
 */
internal class ModelInstaller(
    private val store: ModelStore,
    private val space: ModelSpace,
    private val retryDelaysMillis: List<Long> = listOf(1_000, 2_000, 4_000, 8_000, 15_000),
    private val nanoTime: () -> Long = System::nanoTime,
) {
    suspend fun install(spec: ModelSpec, source: ByteSource, report: (InstallActivity) -> Unit): InstalledModel =
        coroutineScope {
            // 읽느라 기다리는 스레드는 취소를 모른다. 취소되면 읽던 곳을 닫아 깨운다.
            val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    source.close()
                }
            }
            try {
                if (source.size != spec.file.size) fail(if (source.isRemote) Kind.SERVER_MISMATCH else Kind.WRONG_FILE)
                // 자리가 없으면 빈 파일도 만들지 않는다. 꽉 찬 저장소에는 그것조차 쓰지 못한다.
                requireSpace(spec.file.size - store.partialLength(spec))
                onStorage { store.openPartial(spec) }.use { fill(it, spec, source, Throttle(report, nanoTime)) }
                onStorage { store.commit(spec) }
            } finally {
                closer.cancel()
            }
        }

    private suspend fun fill(partial: PartialFile, spec: ModelSpec, source: ByteSource, progress: Throttle) {
        val context = currentCoroutineContext()
        repeat(VERIFY_ROUNDS) {
            receive(partial, spec, source, progress)
            var checked = 0L
            progress.force(InstallActivity.Verifying(0, spec.file.size))
            val result = onStorage {
                partial.check {
                    context.ensureActive()
                    checked += it
                    progress.report(InstallActivity.Verifying(checked, spec.file.size))
                }
            }
            if (result.sha256 == spec.file.sha256) return
            partial.keepOnly(result.goodBlocks)
        }
        // 맞는 블록을 거듭 적어도 다시 읽으면 다르다.
        fail(Kind.STORAGE_FAILED)
    }

    private suspend fun receive(partial: PartialFile, spec: ModelSpec, source: ByteSource, progress: Throttle) {
        val missing = partial.missingBlocks()
        if (missing.isEmpty()) return
        reserve(partial, spec.file.size)
        val buffer = ByteArray(spec.file.blockSize)
        val speed = SpeedMeter(nanoTime)
        var wrong = 0
        progress.force(InstallActivity.Receiving(partial.goodBytes, spec.file.size, 0))
        for (block in missing) {
            val before = partial.goodBytes
            val isGood = fetch(spec, source, block, buffer) { blockBytes, newBytes ->
                speed.add(newBytes)
                progress.report(InstallActivity.Receiving(before + blockBytes, spec.file.size, speed.bytesPerSecond()))
            }
            if (isGood) {
                onStorage { partial.write(block, buffer) }
            } else {
                wrong++
                // 처음 몇 블록이 하나도 맞지 않으면 깨진 것이 아니라 다른 파일이다.
                if (partial.goodBytes == 0L && wrong >= WRONG_FILE_BLOCKS) fail(Kind.WRONG_FILE)
            }
        }
        // 작은 모델은 블록이 몇 개뿐이라 위에서 못 거를 수 있다.
        if (wrong > 0) if (partial.goodBytes == 0L) fail(Kind.WRONG_FILE) else fail(Kind.FILE_DAMAGED, wrong.toLong())
    }

    private fun requireSpace(needed: Long) {
        if (needed <= 0) return
        val short = needed + ROOM_FOR_RECORDING_BYTES - space.available()
        if (short > 0) fail(Kind.NO_SPACE, short)
    }

    private fun reserve(partial: PartialFile, size: Long) {
        val needed = size - partial.length
        if (needed <= 0) return
        try {
            partial.reserve(space::allocate)
        } catch (_: IOException) {
            fail(Kind.NO_SPACE, needed)
        }
    }

    /**
     * 블록 하나를 [buffer] 에 채우고 맞는지 돌려준다.
     *
     * 서버에서 온 것이 틀리면 그 블록만 다시 받는다. 파일은 다시 읽어도 같으므로 한 번만 본다.
     */
    private suspend fun fetch(
        spec: ModelSpec,
        source: ByteSource,
        block: Int,
        buffer: ByteArray,
        onBytes: (blockBytes: Long, newBytes: Int) -> Unit,
    ): Boolean {
        val context = currentCoroutineContext()
        val length = spec.file.blockLength(block)
        var failures = 0
        var mismatches = 0
        while (true) {
            var received = 0L
            try {
                source.read(spec.file.blockStart(block), buffer, 0, length) {
                    context.ensureActive()
                    received += it
                    onBytes(received, it)
                }
            } catch (e: IOException) {
                // 취소되어 닫힌 것이면 여기서 끝난다.
                context.ensureActive()
                if (!source.isRemote) fail(Kind.FILE_UNREADABLE)
                if (e is ServerRefusedException) fail(Kind.SERVER_REFUSED, e.code.toLong())
                if (e is ServerMismatchException) fail(Kind.SERVER_MISMATCH)
                delay(retryDelaysMillis.getOrNull(failures++) ?: throw ConnectionLostException(e))
                continue
            }
            if (PartialFile.sha256(buffer, length) == spec.file.blockHash(block)) return true
            if (!source.isRemote) return false
            if (++mismatches == MISMATCH_LIMIT) fail(Kind.SERVER_MISMATCH)
        }
    }

    private inline fun <T> onStorage(action: () -> T): T = try {
        action()
    } catch (_: IOException) {
        fail(Kind.STORAGE_FAILED)
    }

    private fun fail(kind: Kind, amount: Long = 0): Nothing = throw InstallFailure(InstallProblem(kind, amount))

    private companion object {
        const val VERIFY_ROUNDS = 2
        const val WRONG_FILE_BLOCKS = 4
        const val MISMATCH_LIMIT = 3
    }
}

/** 화면이 다시 그릴 만큼만 알린다. */
private class Throttle(private val send: (InstallActivity) -> Unit, private val nanoTime: () -> Long) {
    private var last = 0L

    fun report(activity: InstallActivity) {
        if (nanoTime() - last >= INTERVAL_NANOS) force(activity)
    }

    fun force(activity: InstallActivity) {
        last = nanoTime()
        send(activity)
    }

    private companion object {
        const val INTERVAL_NANOS = 200_000_000L
    }
}

/** 지난 몇 초 동안의 빠르기. 처음 1초는 들쭉날쭉해 0 으로 둔다. */
private class SpeedMeter(private val nanoTime: () -> Long) {
    private val samples = ArrayDeque<Pair<Long, Long>>()
    private var total = 0L

    fun add(bytes: Int) {
        total += bytes
        val now = nanoTime()
        if (samples.isEmpty() || now - samples.last().first >= SAMPLE_NANOS) samples.addLast(now to total)
        while (now - samples.first().first > WINDOW_NANOS && samples.size > 1) samples.removeFirst()
    }

    fun bytesPerSecond(): Long {
        val (since, bytes) = samples.firstOrNull() ?: return 0
        val elapsed = nanoTime() - since
        return if (elapsed < MINIMUM_NANOS) 0 else ((total - bytes) * 1e9 / elapsed).toLong()
    }

    private companion object {
        const val SAMPLE_NANOS = 250_000_000L
        const val MINIMUM_NANOS = 1_000_000_000L
        const val WINDOW_NANOS = 8_000_000_000L
    }
}
