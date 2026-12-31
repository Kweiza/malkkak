package app.malgyeol.core.audio.capture

import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.countingPcm
import app.malgyeol.core.audio.wav.WavReader
import app.malgyeol.core.audio.wav.WavRepair
import app.malgyeol.core.audio.wav.WavWriter
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

class CaptureEngineTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout.seconds(20)

    private val format = PcmFormat(48_000)
    private val wav by lazy { File(folder.root, "audio.wav") }
    private val gaps = CopyOnWriteArrayList<CaptureGap>()
    private val mustStop = LinkedBlockingQueue<StopReason>()
    private val listener = object : CaptureEngine.Listener {
        override fun onGap(gap: CaptureGap) { gaps += gap }
        override fun onMustStop(reason: StopReason) { mustStop += reason }
    }

    /** 이어지는 표본을 내준다. 읽은 만큼만 앞으로 가므로 파일에서 빠진 표본을 바로 찾을 수 있다. */
    private inner class FakeMicrophone : PcmSource {
        override val format = this@CaptureEngineTest.format
        @Volatile var nextFrame = 0L
        @Volatile var failNextRead = false
        @Volatile var failStarts = 0
        @Volatile var isStarted = false
        @Volatile var startCount = 0

        override fun start() {
            if (failStarts > 0) {
                failStarts--
                throw PcmSourceException("시험용 실패")
            }
            startCount++
            isStarted = true
        }

        override fun read(buffer: ByteArray): Int {
            if (failNextRead) {
                failNextRead = false
                throw PcmSourceException("시험용 끊김")
            }
            Thread.sleep(1)
            countingPcm(nextFrame, buffer.size / 2).copyInto(buffer)
            nextFrame += buffer.size / 2
            return buffer.size
        }

        override fun stop() { isStarted = false }
        override fun close() { isStarted = false }
    }

    private fun engine(source: PcmSource, storage: StorageProbe = StorageProbe { Long.MAX_VALUE / 1_000_000 }) =
        CaptureEngine({ source }, WavWriter.create(wav, format), storage, listener, reopenDelayMillis = 5)

    private fun waitUntil(condition: () -> Boolean) {
        while (!condition()) Thread.sleep(1)
    }

    /** 파일의 표본이 0번 프레임부터 하나도 빠지지 않고 이어지는지 본다. */
    private fun assertContinuous(frames: Long) {
        WavReader(wav).use { reader ->
            assertThat(reader.frames).isEqualTo(frames)
            val buffer = ByteArray(9_600)
            var at = 0L
            while (true) {
                val read = reader.read(buffer)
                if (read < 0) break
                assertThat(buffer.copyOf(read)).isEqualTo(countingPcm(at, read / 2))
                at += read / 2
            }
        }
    }

    @Test
    fun `마이크가 준 표본이 빠짐없이 순서대로 파일에 남는다`() {
        val mic = FakeMicrophone()
        val engine = engine(mic).apply { start() }
        waitUntil { engine.positionMillis > 5_000 }
        val result = engine.stop(StopReason.USER)

        assertThat(result.reason).isEqualTo(StopReason.USER)
        assertThat(result.frames).isEqualTo(mic.nextFrame)
        assertContinuous(result.frames)
    }

    @Test
    fun `끝내기를 여러 번 불러도 결과는 하나다`() {
        val engine = engine(FakeMicrophone()).apply { start() }
        waitUntil { engine.positionMillis > 100 }
        assertThat(engine.stop(StopReason.USER)).isSameInstanceAs(engine.stop(StopReason.STORAGE_FULL))
    }

    @Test
    fun `일시정지 동안 마이크를 놓고, 다시 시작하면 이어 붙는다`() {
        val mic = FakeMicrophone()
        val engine = engine(mic).apply { start() }
        waitUntil { engine.positionMillis > 200 }
        engine.pause()
        waitUntil { engine.status.value.phase == CapturePhase.PAUSED }
        assertThat(mic.isStarted).isFalse()
        val framesAtPause = mic.nextFrame
        Thread.sleep(50)
        assertThat(mic.nextFrame).isEqualTo(framesAtPause)

        engine.resume()
        waitUntil { mic.nextFrame > framesAtPause + 9_600 }
        val result = engine.stop(StopReason.USER)

        assertContinuous(result.frames)
        val gap = gaps.single()
        assertThat(gap.reason).isEqualTo(GapReason.USER_PAUSE)
        assertThat(gap.positionMillis).isEqualTo(format.framesToMillis(framesAtPause))
        assertThat(gap.lostMillis).isAtLeast(50)
    }

    @Test
    fun `일시정지한 채로 끝내도 파일이 온전하다`() {
        val engine = engine(FakeMicrophone()).apply { start() }
        waitUntil { engine.positionMillis > 100 }
        engine.pause()
        waitUntil { engine.status.value.phase == CapturePhase.PAUSED }
        assertContinuous(engine.stop(StopReason.USER).frames)
    }

    @Test
    fun `통화로 무음이 된 동안은 쓰지 않고 빈 길이를 남긴다`() {
        val mic = FakeMicrophone()
        val engine = engine(mic).apply { start() }
        waitUntil { engine.positionMillis > 200 }
        engine.setSilencedBySystem(true)
        waitUntil { engine.status.value.interruption == Interruption.SILENCED_BY_SYSTEM }
        val held = engine.positionMillis
        Thread.sleep(50)
        assertThat(engine.positionMillis).isEqualTo(held)

        engine.setSilencedBySystem(false)
        waitUntil { engine.positionMillis > held }
        assertThat(engine.status.value.phase).isEqualTo(CapturePhase.RECORDING)
        engine.stop(StopReason.USER)

        val gap = gaps.single()
        assertThat(gap.reason).isEqualTo(GapReason.SILENCED_BY_SYSTEM)
        assertThat(gap.positionMillis).isEqualTo(held)
        assertThat(gap.lostMillis).isGreaterThan(0)
    }

    @Test
    fun `마이크를 잃으면 다시 열고 같은 파일에 잇는다`() {
        val mic = FakeMicrophone()
        val engine = engine(mic).apply { start() }
        waitUntil { engine.positionMillis > 200 }
        mic.failStarts = 3
        mic.failNextRead = true
        waitUntil { mic.startCount == 2 }
        val resumedAt = mic.nextFrame
        waitUntil { mic.nextFrame > resumedAt + 4_800 }
        val result = engine.stop(StopReason.USER)

        assertContinuous(result.frames)
        assertThat(gaps.single().reason).isEqualTo(GapReason.DEVICE_LOST)
    }

    @Test
    fun `마이크를 잃은 채로도 끝낼 수 있다`() {
        val mic = FakeMicrophone()
        val engine = engine(mic).apply { start() }
        waitUntil { engine.positionMillis > 100 }
        mic.failStarts = Int.MAX_VALUE
        mic.failNextRead = true
        waitUntil { engine.status.value.interruption == Interruption.DEVICE_LOST }
        assertContinuous(engine.stop(StopReason.USER).frames)
    }

    @Test
    fun `저장공간이 바닥나면 멈추라고 알리고 받은 데까지 남긴다`() {
        var available = StoragePolicy.RESERVE_BYTES * 2
        var now = 0L
        val mic = FakeMicrophone()
        val engine = CaptureEngine(
            { mic }, WavWriter.create(wav, format), { available }, listener,
            nanoTime = { now += 20_000_000; now },
        ).apply { start() }
        waitUntil { engine.positionMillis > 100 }
        available = StoragePolicy.RESERVE_BYTES
        val reason = mustStop.poll(10, TimeUnit.SECONDS)!!
        val result = engine.stop(reason)

        assertThat(result.reason).isEqualTo(StopReason.STORAGE_FULL)
        assertThat(result.frames).isEqualTo(mic.nextFrame)
        assertContinuous(result.frames)
    }

    @Test
    fun `쓰기가 실패하면 멈추라고 알리고 그 전까지는 되살릴 수 있다`() {
        val mic = FakeMicrophone()
        val writer = WavWriter.create(wav, format)
        val engine = CaptureEngine({ mic }, writer, { Long.MAX_VALUE / 1_000_000 }, listener).apply { start() }
        waitUntil { engine.positionMillis > 100 }
        writer.close() // 파일 기술자를 잃은 것과 같다. 이 뒤의 write 는 모두 실패한다.

        assertThat(mustStop.poll(10, TimeUnit.SECONDS)).isEqualTo(StopReason.WRITE_FAILED)
        assertThrows(java.io.IOException::class.java) { engine.stop(StopReason.WRITE_FAILED) }
        val repaired = WavRepair.repair(wav, format)
        assertThat(repaired.frames).isAtLeast(4_800)
        assertContinuous(repaired.frames)
    }

    /** 블록마다 [script] 가 정한 만큼 시계가 간다. null 이면 멈출 때까지 아무것도 주지 않는다. */
    private inner class ScriptedMicrophone(private val clock: AtomicLong, private val script: (block: Int) -> Long?) : PcmSource {
        override val format = this@CaptureEngineTest.format
        private var block = 0
        private val stopped = CountDownLatch(1)

        override fun start() = Unit
        override fun read(buffer: ByteArray): Int {
            val passed = script(block++)
            if (passed == null) {
                stopped.await()
                throw PcmSourceException("멈췄다")
            }
            clock.addAndGet(passed * 1_000_000)
            return buffer.size
        }

        override fun stop() = stopped.countDown()
        override fun close() = Unit
    }

    private fun engine(clock: AtomicLong, script: (block: Int) -> Long?) = CaptureEngine(
        { ScriptedMicrophone(clock, script) }, WavWriter.create(wav, format), { Long.MAX_VALUE / 1_000_000 }, listener,
        nanoTime = clock::get,
    )

    @Test
    fun `잃은 소리를 잃은 자리에 적고, 끝낼 때까지 오지 않은 것도 센다`() {
        val clock = AtomicLong(1)
        val engine = engine(clock) { block ->
            when {
                block == 50 -> 720 // 1초 자리에서 700ms 를 잃었다
                block < 100 -> 20
                else -> null
            }
        }.apply { start() }
        waitUntil { engine.positionMillis == 2_000L }
        clock.addAndGet(400_000_000) // 그 뒤로는 아무것도 오지 않았다
        assertThat(engine.stop(StopReason.USER).durationMillis).isEqualTo(2_000)
        assertThat(gaps).containsExactly(CaptureGap(1_000, 1_100, GapReason.OVERRUN))
    }

    @Test
    fun `멈춘 채로 한참 있다 끝내도 잃은 것으로 세지 않는다`() {
        val clock = AtomicLong(1)
        val engine = engine(clock) { Thread.sleep(1); 20 }.apply { start() }
        waitUntil { engine.positionMillis > 200 }
        engine.pause()
        waitUntil { engine.status.value.phase == CapturePhase.PAUSED }
        clock.addAndGet(60_000_000_000)
        engine.stop(StopReason.USER)
        assertThat(gaps).isEmpty()
    }

    @Test
    fun `멈췄다 이으면 멈춘 시간만 적는다`() {
        val clock = AtomicLong(1)
        val engine = engine(clock) { Thread.sleep(1); 20 }.apply { start() }
        waitUntil { engine.positionMillis > 200 }
        engine.pause()
        waitUntil { engine.status.value.phase == CapturePhase.PAUSED }
        val pausedAt = engine.positionMillis
        clock.addAndGet(60_000_000_000)
        engine.resume()
        waitUntil { engine.positionMillis > pausedAt + 200 }
        engine.stop(StopReason.USER)
        assertThat(gaps.map { it.reason to it.lostMillis }).containsExactly(GapReason.USER_PAUSE to 60_000L)
    }

    @Test
    fun `마이크를 열지 못하면 시작에서 바로 알린다`() {
        val mic = FakeMicrophone().apply { failStarts = 1 }
        assertThrows(PcmSourceException::class.java) { engine(mic).start() }
    }
}
