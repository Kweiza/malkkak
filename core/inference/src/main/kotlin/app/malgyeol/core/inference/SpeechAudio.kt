package app.malgyeol.core.inference

import java.io.File

/**
 * 엔진이 읽는 소리. 16kHz 모노 float32 WAV 이고, 0번 표본이 원본 녹음의 0초다.
 *
 * 전사와 화자 분리가 같은 시간축을 보도록 둘 다 이것만 받는다. 무음을 잘라 붙인 소리를 넣지 않는다.
 * 엔진은 파일을 매핑하거나 조금씩 읽는다. 전체를 메모리에 올리지 않는다.
 */
data class SpeechAudio(val file: File, val totalSamples: Long) {
    companion object {
        const val SAMPLE_RATE_HZ = 16_000

        /** 표본이 시작하는 자리. 머리는 늘 이 크기다. */
        const val HEADER_BYTES = 44
        const val BYTES_PER_SAMPLE = 4

        fun samplesToMillis(samples: Long): Long = samples * 1000 / SAMPLE_RATE_HZ
    }
}
