package app.malgyeol.core.importer.decode

/**
 * 파일의 시간축에서 소리가 비어 있는 곳을 찾는다.
 *
 * 표본만 이어 붙이면 영상 앞의 빈 시간이나 도중에 끊긴 자리만큼 뒤가 모두 당겨진다. 그러면 전사 시각이
 * 원본 파일과 어긋나 그 영상의 자막으로 쓸 수 없다.
 *
 * 두 가지를 함께 본다. 바로 앞 조각의 끝에서 훌쩍 뛰었고, 처음부터 센 자리로도 모자라야 빈 곳이다.
 * OGG 는 여러 조각에 같은 시각을 적어 두었다가 한꺼번에 뛰고(앞의 것만 보면 틀린다), 시계가 조금 느린 기기의
 * 파일은 어긋남이 천천히 쌓인다(뒤의 것만 보면 말 사이에 무음을 끼운다).
 */
internal class Timeline {
    private var position = 0L
    private var previousEnd = 0L
    private var filled = 0L

    /** 이 조각 앞에 넣을 무음의 길이(µs). [endMicros] 를 넘는 자리로 뛰는 것은 깨진 시각으로 보고 따르지 않는다. */
    fun gapBefore(presentationMicros: Long, lengthMicros: Long, endMicros: Long?): Long {
        val jump = minOf(presentationMicros - previousEnd, presentationMicros - position)
        val isBelievable = if (endMicros != null) presentationMicros <= endMicros else jump <= UNKNOWN_END_LIMIT
        val gap = if (jump > TOLERANCE && isBelievable && filled + jump <= FILL_LIMIT) jump else 0
        filled += gap
        position += gap + lengthMicros
        previousEnd = presentationMicros + lengthMicros
        return gap
    }

    private companion object {
        /** 압축 형식이 앞에 붙이는 무음(AAC 는 최대 48ms)과 조각 하나의 길이보다 길다. */
        const val TOLERANCE = 100_000L

        const val UNKNOWN_END_LIMIT = 60_000_000L

        /**
         * 파일 하나에 넣는 무음의 합. 한 시간이고 48kHz 에서 346MB 다.
         *
         * 적힌 길이도 파일이 하는 말이라, 몇 KB 짜리 파일이 며칠이라고 적어 저장공간을 무음으로 다 채울 수 있다.
         */
        const val FILL_LIMIT = 3_600_000_000L
    }
}
