package app.malgyeol.core.audio.capture

import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.wav.WavWriter
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.BlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 마이크에서 디스크까지 표본을 옮긴다.
 *
 * 읽는 스레드와 쓰는 스레드를 나눈다. 저장장치가 몇 초 멈칫해도 읽기는 계속되고, 표본은 미리 잡아 둔
 * 블록에 쌓인다. 블록이 모두 차면 읽기가 기다리고 그동안은 AudioRecord 안쪽 버퍼가 받는다.
 *
 * 시간축은 「디스크에 쓴 프레임 수」 하나뿐이다. 북마크, 메모, 빈 구간이 모두 이 축 위에 놓인다.
 * 일시정지와 끼어들기 동안에는 축이 흐르지 않고, 대신 [Listener.onGap] 으로 얼마나 비었는지 알린다.
 */
class CaptureEngine(
    private val openSource: () -> PcmSource,
    private val writer: WavWriter,
    private val storage: StorageProbe,
    private val listener: Listener,
    private val nanoTime: () -> Long = System::nanoTime,
    private val reopenDelayMillis: Long = 1_000,
) {
    /** 쓰는 스레드에서 불린다. 그 안에서 [stop] 을 바로 부르면 서로 기다리게 되므로 다른 스레드로 넘긴다. */
    interface Listener {
        fun onGap(gap: CaptureGap)

        /** 사용자가 끝내지 않았는데 멈춰야 한다. 받는 쪽이 [stop] 을 부른다. */
        fun onMustStop(reason: StopReason)
    }

    private class Block(size: Int) {
        val pcm = ByteArray(size)
        var byteCount = 0
        var readAt = 0L
        var isSilenced = false
    }

    private sealed interface Message {
        class Pcm(val block: Block) : Message
        class Gap(val startedAt: Long, val lostMillis: Long, val reason: GapReason) : Message
        class End(val at: Long) : Message
    }

    private val format: PcmFormat = writer.format
    private val storagePolicy = StoragePolicy(format)
    private val free: BlockingQueue<Block> = ArrayBlockingQueue(BLOCKS)
    private val filled: BlockingQueue<Message> = ArrayBlockingQueue(BLOCKS + CONTROL_SLOTS)

    private val controlLock = ReentrantLock()
    private val controlChanged = controlLock.newCondition()
    private var isPaused = false
    private var isStopping = false
    private var stopAskedAt = 0L

    @Volatile private var isSilencedBySystem = false
    private val currentSource = AtomicReference<PcmSource?>()
    private val forcedStop = AtomicReference<StopReason?>()

    private val stopLock = Any()
    private var result: CaptureResult? = null

    private val _status = MutableStateFlow(CaptureStatus(CapturePhase.RECORDING))
    val status: StateFlow<CaptureStatus> = _status.asStateFlow()

    private val _meter = MutableStateFlow(CaptureMeter.EMPTY)
    val meter: StateFlow<CaptureMeter> = _meter.asStateFlow()

    /** 지금 녹음 시간축의 위치. 북마크와 메모가 붙는 자리다. */
    @Volatile
    var positionMillis: Long = 0
        private set

    /** 소리를 더 받지 않기로 한 때. 읽는 스레드만 만진다. */
    private var endedAt = 0L

    private lateinit var readThread: Thread
    private lateinit var writeThread: Thread

    /** 마이크를 열고 녹음을 시작한다. 열지 못하면 아무 스레드도 띄우지 않고 던진다. */
    @Throws(PcmSourceException::class)
    fun start() {
        currentSource.set(openStarted())
        repeat(BLOCKS) { free.put(Block(format.bytesPerSecond / BLOCKS_PER_SECOND)) }
        writeThread = thread(name = "capture-write") { writeLoop() }
        readThread = thread(name = "capture-read") { readLoop() }
    }

    fun pause() = updateControl { isPaused = true }

    fun resume() = updateControl { isPaused = false }

    /** 시스템이 우리 입력을 무음으로 바꿨는지 알려 준다. 그동안 온 0 은 기록하지 않는다. */
    fun setSilencedBySystem(silenced: Boolean) {
        isSilencedBySystem = silenced
    }

    /** 남은 표본을 모두 쓰고 파일을 닫는다. 여러 번 불러도 같은 결과다. 기다리므로 UI 스레드에서 부르지 않는다. */
    @Throws(IOException::class)
    fun stop(reason: StopReason): CaptureResult = synchronized(stopLock) {
        result ?: run {
            updateControl {
                isStopping = true
                stopAskedAt = nanoTime()
            }
            readThread.join(READ_STOP_TIMEOUT_MILLIS)
            // 오디오 장치가 멎어 read 가 돌아오지 않는 경우에만 밖에서 풀어 준다.
            if (readThread.isAlive) {
                currentSource.get()?.stop()
                readThread.join()
            }
            writeThread.join()
            CaptureResult(format, writer.finish(), forcedStop.get() ?: reason)
        }.also { result = it }
    }

    private inline fun updateControl(change: () -> Unit) = controlLock.withLock {
        change()
        controlChanged.signalAll()
    }

    private fun openStarted(): PcmSource {
        val source = openSource()
        try {
            check(source.format == format) { "마이크 형식과 파일 형식이 다르다" }
            source.start()
            return source
        } catch (e: PcmSourceException) {
            source.close()
            throw e
        }
    }

    private fun setPhase(phase: CapturePhase, interruption: Interruption? = null) =
        _status.update { it.copy(phase = phase, interruption = interruption) }

    private fun millisSince(start: Long) = (nanoTime() - start) / 1_000_000

    // ---- 읽는 스레드 ----

    private fun readLoop() {
        currentSource.get()?.prepareReadThread()
        try {
            while (awaitRunnable()) {
                val source = currentSource.get()
                if (source == null) reopenSource() else readBlock(source)
            }
        } finally {
            closeSource()
            filled.put(Message.End(endedAt))
        }
    }

    private fun readBlock(source: PcmSource) {
        val block = free.take()
        try {
            block.byteCount = source.read(block.pcm)
        } catch (_: PcmSourceException) {
            free.put(block)
            closeSource()
            return
        }
        block.readAt = nanoTime()
        block.isSilenced = isSilencedBySystem
        filled.put(Message.Pcm(block))
    }

    private fun closeSource() {
        currentSource.getAndSet(null)?.close()
    }

    /** 일시정지 동안 마이크를 놓고 기다린다. 끝내야 하면 false. */
    private fun awaitRunnable(): Boolean {
        val pausedAt = nanoTime()
        controlLock.withLock {
            endedAt = stopAskedAt
            if (isStopping) return false
            if (!isPaused) return true
            currentSource.get()?.stop()
            setPhase(CapturePhase.PAUSED)
            while (isPaused && !isStopping) controlChanged.await()
            endedAt = pausedAt
            if (isStopping) return false
        }
        filled.put(Message.Gap(pausedAt, millisSince(pausedAt), GapReason.USER_PAUSE))
        setPhase(CapturePhase.RECORDING)
        try {
            currentSource.get()?.start()
        } catch (_: PcmSourceException) {
            closeSource()
        }
        return true
    }

    /** 잃은 마이크를 될 때까지 다시 연다. 그 사이 끝내기나 일시정지가 들어오면 돌아가서 그것부터 따른다. */
    private fun reopenSource() {
        val lostAt = nanoTime()
        setPhase(CapturePhase.INTERRUPTED, Interruption.DEVICE_LOST)
        while (currentSource.get() == null && awaitReopen()) {
            try {
                currentSource.set(openStarted())
                setPhase(CapturePhase.RECORDING)
            } catch (_: PcmSourceException) {
                // 다음 차례에 다시 연다. 그동안 화면과 알림에는 끼어들기 상태로 보인다.
            }
        }
        filled.put(Message.Gap(lostAt, millisSince(lostAt), GapReason.DEVICE_LOST))
    }

    private fun awaitReopen(): Boolean = controlLock.withLock {
        if (!isStopping && !isPaused) controlChanged.await(reopenDelayMillis, TimeUnit.MILLISECONDS)
        !isStopping && !isPaused
    }

    // ---- 쓰는 스레드 ----

    private fun writeLoop() {
        val sink = Sink()
        while (true) {
            when (val message: Message = filled.take()) {
                is Message.Pcm -> {
                    sink.accept(message.block)
                    free.put(message.block)
                }
                is Message.Gap -> sink.gap(message)
                is Message.End -> return sink.end(message.at)
            }
        }
    }

    /** 쓰는 스레드만 만지는 상태를 모은다. */
    private inner class Sink {
        private val drops = DropDetector(format)
        private val waveform = LiveWaveform(format)
        private var isWriteBroken = false
        private var silencedMillis = 0L
        private var lastSyncAt = nanoTime()
        private var remainingMillis: Long? = null

        fun accept(block: Block) {
            val frames = block.byteCount / format.frameBytes
            if (block.isSilenced) return addSilence(format.framesToMillis(frames.toLong()))
            endSilence()
            if (!write(block)) return

            drops.onFrames(block.readAt, frames)?.let(::report)
            waveform.add(block.pcm, block.byteCount, ::publish)
            if (block.readAt - lastSyncAt >= SYNC_INTERVAL_NANOS) sync(block.readAt)
        }

        fun gap(gap: Message.Gap) {
            end(gap.startedAt)
            listener.onGap(CaptureGap(positionMillis, gap.lostMillis, gap.reason))
        }

        /** 이어지던 소리가 [at] 에서 끊긴다. */
        fun end(at: Long) {
            endSilence()
            drops.end(at)?.let(::report)
        }

        private fun report(drop: Drop) {
            listener.onGap(CaptureGap(positionMillis - format.framesToMillis(drop.framesAgo), drop.lostMillis, GapReason.OVERRUN))
        }

        private fun addSilence(millis: Long) {
            if (silencedMillis == 0L) {
                _status.update {
                    if (it.phase != CapturePhase.RECORDING) return@update it
                    it.copy(phase = CapturePhase.INTERRUPTED, interruption = Interruption.SILENCED_BY_SYSTEM)
                }
            }
            silencedMillis += millis
        }

        private fun endSilence() {
            if (silencedMillis == 0L) return
            drops.end()?.let(::report)
            listener.onGap(CaptureGap(positionMillis, silencedMillis, GapReason.SILENCED_BY_SYSTEM))
            silencedMillis = 0
            _status.update {
                if (it.interruption != Interruption.SILENCED_BY_SYSTEM) return@update it
                it.copy(phase = CapturePhase.RECORDING, interruption = null)
            }
        }

        /** 한 번 실패한 뒤에는 더 쓰지 않는다. 반쪽 프레임 뒤에 이어 쓰면 나머지가 모두 어긋난다. */
        private fun write(block: Block): Boolean {
            if (isWriteBroken) return false
            try {
                writer.append(block.pcm, block.byteCount)
                positionMillis = format.framesToMillis(writer.frames)
            } catch (_: IOException) {
                breakWriting()
            }
            return !isWriteBroken
        }

        private fun publish(level: SoundLevel) {
            _status.update { if (it.isInputDead == waveform.isInputDead) it else it.copy(isInputDead = waveform.isInputDead) }
            _meter.value = CaptureMeter(positionMillis, level, waveform.snapshot(), remainingMillis)
        }

        private fun sync(now: Long) {
            lastSyncAt = now
            try {
                writer.sync()
            } catch (_: IOException) {
                return breakWriting()
            }
            val available = storage.availableBytes()
            remainingMillis = storagePolicy.remainingMillis(available)
            val isLow = storagePolicy.isLow(available)
            _status.update { if (it.isStorageLow == isLow) it else it.copy(isStorageLow = isLow) }
            if (storagePolicy.mustStop(available)) forceStop(StopReason.STORAGE_FULL)
        }

        private fun breakWriting() {
            isWriteBroken = true
            forceStop(StopReason.WRITE_FAILED)
        }

        private fun forceStop(reason: StopReason) {
            if (forcedStop.compareAndSet(null, reason)) listener.onMustStop(reason)
        }
    }

    companion object {
        /** 전원이 끊겨도 잃는 것은 이 시간 안쪽이다. */
        const val SYNC_INTERVAL_NANOS = 2_000_000_000L
        private const val BLOCKS_PER_SECOND = 50
        private const val BLOCKS = BLOCKS_PER_SECOND * 10
        private const val CONTROL_SLOTS = 16
        private const val READ_STOP_TIMEOUT_MILLIS = 500L
    }
}
