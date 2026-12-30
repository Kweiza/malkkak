package app.malgyeol.core.processing

import android.app.ActivityManager
import android.content.Context
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.VerifiedModels
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** 녹음하는 동안 미리 처리해도 되는지. */
interface HeadStartGate {
    /** 모으기 시작하면 지금 값부터 나온다. false 가 되면 하던 것도 버린다. */
    val isOpen: Flow<Boolean>

    /** 열려 있고 엔진을 올릴 메모리도 있을 때 돌아온다. */
    suspend fun awaitOpen()
}

/**
 * 사용자가 켰고, NPU 를 쓸 수 있고, 뜨겁지 않고, 배터리가 넉넉할 때만 연다.
 *
 * 메모리는 시작할 때만 본다. 엔진이 돌면 줄어드는 것이 당연해 도중에 보면 스스로를 멈추게 된다.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DeviceHeadStartGate(
    private val context: Context,
    settings: ProcessingSettings,
    transcriber: Transcriber,
    models: VerifiedModels,
    isHot: Flow<Boolean>,
    power: Flow<Power>,
) : HeadStartGate {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        settings: ProcessingSettings,
        transcriber: Transcriber,
        models: VerifiedModels,
        heat: HeatMonitor,
        power: PowerMonitor,
    ) : this(context, settings, transcriber, models, heat.isHot, power.power)

    /** 이 기기에서 할 수 있고 사용자가 켰다. */
    private val isWanted: Flow<Boolean> = combine(
        settings.startsWhileRecording,
        transcriber.device.map { it == ComputeDevice.NPU },
        models.observe(ModelRole.TRANSCRIPTION).map { it != null },
    ) { isOn, isOnNpu, hasModel -> isOn && isOnNpu && hasModel }

    /** 하지 않을 때는 열과 배터리를 묻지도 않는다. */
    override val isOpen: Flow<Boolean> = combine(isWanted, settings.autoTranscription) { isWanted, auto ->
        if (isWanted) auto else AutoTranscription.OFF
    }.distinctUntilChanged().flatMapLatest { auto ->
        if (auto == AutoTranscription.OFF) flowOf(false)
        else combine(isHot, power) { isHot, power -> !isHot && maySpendWhileRecording(auto, power) }
    }.distinctUntilChanged()

    override suspend fun awaitOpen() {
        while (true) {
            isOpen.first { it }
            if (hasRoom()) return
            delay(LOOK_AGAIN)
        }
    }

    private fun hasRoom(): Boolean {
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        return !memory.lowMemory && memory.availMem >= ROOM_BYTES
    }

    private companion object {
        /** NPU 로 전사하는 엔진은 많을 때 1.1GB 를 차지했다(docs/HARDWARE_ACCELERATION.md 의 「전사 전체」). 그만큼을 더 남긴다. */
        const val ROOM_BYTES = 2_200_000_000L

        val LOOK_AGAIN = 30.seconds
    }
}
