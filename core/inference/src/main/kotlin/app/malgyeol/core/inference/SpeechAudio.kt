package app.malgyeol.core.inference

import java.io.File

/**
 * 엔진이 읽는 소리. 16kHz 모노 float32 WAV 이고, 0번 표본이 원본 녹음의 0초다.
 *
 * 전사와 화자 분리가 같은 시간축을 보도록 둘 다 이것만 받는다. 무음을 잘라 붙인 소리를 넣지 않는다.
 * 엔진은 파일을 매핑하거나 조금씩 읽는다. 전체를 메모리에 올리지 않는다.
 *
 * @property isGrowing 녹음하는 중이라 뒤가 더 온다. 엔진은 뒤에 무엇이 오든 바뀌지 않는 결과만 내고, 녹음에 CPU 를 양보한다.
 */
data class SpeechAudio(val file: File, val totalSamples: Long, val isGrowing: Boolean = false) {
    /**
     * [endSample] 에서 끝나는 조각을 써도 되는가.
     *
     * 전사 엔진은 앞에서부터 30~35초마다 가장 조용한 자리에서 자르고 조각마다 따로 푼다. 그래서 뒤가 더 와도 바뀌는 것은 마지막
     * 조각뿐이다. 바로 뒤에 소리가 조금(두 mel 프레임, 320 표본 미만)만 남으면 이어 할 때 엔진이 그것만 받아 거절하므로, 뒤에 1초는 남은 것만 쓴다.
     */
    fun settles(endSample: Long): Boolean = !isGrowing || totalSamples - endSample >= SAMPLE_RATE_HZ

    companion object {
        const val SAMPLE_RATE_HZ = 16_000

        /** 표본이 시작하는 자리. 머리는 늘 이 크기다. */
        const val HEADER_BYTES = 44
        const val BYTES_PER_SAMPLE = 4

        fun samplesToMillis(samples: Long): Long = samples * 1000 / SAMPLE_RATE_HZ
    }
}
