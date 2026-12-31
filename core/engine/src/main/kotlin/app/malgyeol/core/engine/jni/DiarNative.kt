package app.malgyeol.core.engine.jni

import java.nio.ByteBuffer

/** `native/diar/include/malgyeol_diar.h`. 버퍼는 모두 직접 버퍼여야 한다. 실패하면 [NativeEngineException] 을 던진다. */
internal object DiarNative {
    init {
        System.loadLibrary("malgyeol_engine")
    }

    /** 정확도 우선. 다른 설정은 실시간용이라 쓰지 않는다. */
    const val PRESET_OFFLINE = 0

    external fun openModel(modelPath: String): Long
    external fun closeModel(model: Long)

    /** 원본 저장소 revision, 가중치 형식, 런타임 */
    external fun describe(model: Long): Array<String>

    /** 표본율, 화자 수, 프레임 하나의 표본 수 */
    external fun layout(model: Long): IntArray

    external fun describePreset(preset: Int): String

    /** [threads] 가 0 이면 엔진 기본값이다. */
    external fun openSession(model: Long, preset: Int, threads: Int): Long
    external fun closeSession(session: Long)
    external fun push(session: Long, pcm: ByteBuffer, samples: Int)
    external fun flush(session: Long)
    external fun samplesAccepted(session: Long): Long
    external fun framesAvailable(session: Long): Long

    /** 꺼낸 프레임 수. 첫 프레임의 번호는 [first] 의 첫 칸에 적힌다. */
    external fun readFrames(session: Long, probabilities: ByteBuffer, capacityFrames: Int, speakers: Int, first: LongArray): Int

    external fun stateSize(session: Long): Int
    external fun saveState(session: Long, buffer: ByteBuffer, capacity: Int): Int
    external fun loadState(session: Long, buffer: ByteBuffer, bytes: Int)

    /** 다른 스레드에서 불러도 된다. */
    external fun cancel(session: Long)
}
