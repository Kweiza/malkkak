package app.malgyeol.core.engine.host

import android.os.SharedMemory
import app.malgyeol.core.engine.DIAR_CANCELLED
import app.malgyeol.core.engine.diarFailure
import app.malgyeol.core.engine.ipc.ActivityMessage
import app.malgyeol.core.engine.ipc.DiarizeCall
import app.malgyeol.core.engine.ipc.IEngineCallback
import app.malgyeol.core.engine.ipc.StartedMessage
import app.malgyeol.core.engine.jni.DiarNative
import app.malgyeol.core.engine.jni.NativeEngineException
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.SpeechAudio
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class DiarizeJob(private val call: DiarizeCall) : EngineJob {
    override val yieldsToRecording get() = call.isGrowing

    override fun run(callback: IEngineCallback): Outcome = try {
        val model = DiarNative.openModel(call.modelPath)
        try {
            diarize(model, callback)
        } finally {
            DiarNative.closeModel(model)
        }
    } catch (e: NativeEngineException) {
        if (e.code == DIAR_CANCELLED) Outcome.Cancelled else Outcome.Failed(diarFailure(e.code), "diar ${e.code}: ${e.message}")
    } catch (e: IOException) {
        Outcome.Failed(EngineFailure.AUDIO_UNREADABLE, e.javaClass.simpleName)
    }

    private fun diarize(model: Long, callback: IEngineCallback): Outcome {
        val (_, precision, runtime) = DiarNative.describe(model)
        val started = StartedMessage().also {
            it.precision = precision
            it.runtime = runtime
            it.settings = DiarNative.describePreset(DiarNative.PRESET_OFFLINE)
            it.deviceName = "CPU"
        }
        if (!callback.onStarted(started)) return Outcome.Cancelled

        val session = DiarNative.openSession(model, DiarNative.PRESET_OFFLINE, THREADS_DEFAULT)
        try {
            call.state?.use { state -> DiarNative.loadState(session, state.mapReadOnly(), state.size) }
            if (DiarNative.samplesAccepted(session) != call.startSample) {
                return Outcome.Failed(EngineFailure.STATE_REJECTED, "이어 갈 자리가 저장된 상태와 다르다")
            }
            val isDone = ActivityOutbox(session, DiarNative.layout(model), callback).use { outbox -> feed(session, outbox) }
            return if (isDone) Outcome.Finished else Outcome.Cancelled
        } finally {
            DiarNative.closeSession(session)
        }
    }

    /** 받는 쪽이 도중에 떠났으면 false. */
    private fun feed(session: Long, outbox: ActivityOutbox): Boolean {
        PcmBlocks(File(call.audioPath), call.startSample, call.totalSamples).use { pcm ->
            while (true) {
                val samples = pcm.next()
                if (samples == 0) break
                DiarNative.push(session, pcm.buffer, samples)
                if (!outbox.deliver()) return false
            }
        }
        // 뒤가 더 올 소리면 거기서 멈춘다. 남겨 둔 끝부분은 다음에 마지막으로 보낸 상태부터 다시 넣는다.
        if (!call.isGrowing) DiarNative.flush(session)
        return outbox.deliver()
    }

    private companion object {
        const val THREADS_DEFAULT = 0
    }
}

/** 쌓인 확률을 꺼내 그 자리의 엔진 상태와 함께 보낸다. */
private class ActivityOutbox(
    private val session: Long,
    layout: IntArray,
    private val callback: IEngineCallback,
) : AutoCloseable {
    private val speakers = layout[1]
    private val frameMicros = (layout[2] * 1_000_000L / layout[0]).toInt()
    private val frames = ByteBuffer.allocateDirect(MAX_FRAMES * speakers * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
    private var state: SharedState? = null

    /** 보낸 것이 저장된 뒤에 돌아온다. 받는 쪽이 멈추라고 하면 false. */
    fun deliver(): Boolean {
        val first = LongArray(1)
        while (DiarNative.framesAvailable(session) > 0) {
            val count = DiarNative.readFrames(session, frames, MAX_FRAMES, speakers, first)
            val saved = saveState()
            val message = ActivityMessage().also {
                it.firstFrame = first[0]
                it.frameMicros = frameMicros
                it.speakerCount = speakers
                it.probabilities = FloatArray(count * speakers).also(frames.asFloatBuffer()::get)
                it.placement = PLACEMENT.toMessage()
                it.nextSample = DiarNative.samplesAccepted(session)
                it.state = saved.memory
                it.stateBytes = saved.used
            }
            if (!callback.onActivity(message)) return false
        }
        return true
    }

    private fun saveState(): SharedState {
        val needed = DiarNative.stateSize(session)
        val target = state?.takeIf { it.memory.size >= needed } ?: SharedState(needed).also {
            state?.close()
            state = it
        }
        target.used = DiarNative.saveState(session, target.buffer, target.memory.size)
        return target
    }

    override fun close() {
        state?.close()
    }

    private class SharedState(size: Int) : AutoCloseable {
        val memory: SharedMemory = SharedMemory.create("diar-state", size)
        val buffer: ByteBuffer = memory.mapReadWrite()
        var used = 0

        override fun close() {
            SharedMemory.unmap(buffer)
            memory.close()
        }
    }

    private companion object {
        /** Binder 한 번에 보낼 수 있는 크기(1MB)보다 훨씬 작게, 엔진이 한 번에 내는 27.2초는 넘게. */
        const val MAX_FRAMES = 3_000

        /** 화자 분리 엔진에는 CPU 말고 다른 길이 없다. 잰 값이 아니라 만들어진 모양에서 아는 것이다. */
        val PLACEMENT = Placement(ComputeDevice.CPU, acceleratorShare = 0.0)
    }
}

/** 16kHz float32 파일을 1초씩 읽는다. */
private class PcmBlocks(file: File, startSample: Long, totalSamples: Long) : AutoCloseable {
    private val channel = FileInputStream(file).channel
    private var remaining = totalSamples - startSample

    val buffer: ByteBuffer = ByteBuffer.allocateDirect(SpeechAudio.SAMPLE_RATE_HZ * SpeechAudio.BYTES_PER_SAMPLE)

    init {
        channel.position(SpeechAudio.HEADER_BYTES + startSample * SpeechAudio.BYTES_PER_SAMPLE)
    }

    /** 읽은 표본 수. 다 읽었으면 0. */
    fun next(): Int {
        val samples = minOf(remaining, SpeechAudio.SAMPLE_RATE_HZ.toLong()).toInt()
        buffer.clear().limit(samples * SpeechAudio.BYTES_PER_SAMPLE)
        while (buffer.hasRemaining()) if (channel.read(buffer) < 0) throw EOFException()
        remaining -= samples
        return samples
    }

    override fun close() = channel.close()
}
