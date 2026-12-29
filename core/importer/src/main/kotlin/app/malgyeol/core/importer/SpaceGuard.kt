package app.malgyeol.core.importer

import app.malgyeol.core.audio.capture.StorageProbe

/**
 * 가져오다가 저장공간을 다 써 버리지 않게 한다.
 *
 * 시작하기 전에 필요한 양을 셈해 거절하지는 않는다. 파일에 적힌 길이가 틀리면 들어갈 파일도 거절하기 때문이다.
 * 해독은 녹음 길이보다 훨씬 빨리 끝나므로, 모자라면 쓰던 것을 지우고 알리는 편이 정확하다.
 */
internal class SpaceGuard(private val probe: StorageProbe) {
    private var unchecked = CHECK_EVERY_BYTES

    /** [bytes] 를 쓰기 전에 부른다. */
    fun spend(bytes: Int) {
        unchecked += bytes
        if (unchecked < CHECK_EVERY_BYTES) return
        if (!hasRoomFor(CHECK_EVERY_BYTES)) throw ImportException(ImportProblem.NO_SPACE)
        unchecked = 0
    }

    fun hasRoomFor(bytes: Long): Boolean = probe.availableBytes() - bytes >= ROOM_FOR_RECORDING

    companion object {
        /** 가져온 뒤에도 녹음할 자리로 남기는 양. 한 시간 반쯤 된다. 모델을 받을 때 남기는 양과 같다. */
        const val ROOM_FOR_RECORDING = 512L * 1024 * 1024
        private const val CHECK_EVERY_BYTES = 8L * 1024 * 1024
    }
}
