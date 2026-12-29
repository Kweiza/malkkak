package app.malgyeol.core.inference

import java.io.Closeable

/**
 * 엔진이 읽는 소리. 16kHz 모노 float32 이고, 0번 표본이 원본 녹음의 0초다.
 *
 * 전사와 화자 분리가 같은 시간축을 보도록 둘 다 이것만 받는다. 무음을 잘라 붙인 소리를 넣지 않는다.
 * 전체를 메모리에 올리지 않고 필요한 구간만 읽는다.
 */
interface AudioInput : Closeable {
    val totalSamples: Long

    /** [startSample] 부터 읽어 [destination] 앞에서부터 채운다. 끝을 넘으면 채운 만큼만 돌려준다. */
    fun read(startSample: Long, destination: FloatArray, count: Int): Int

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
    }
}
