package app.malgyeol.feature.recording

import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** 사용자가 녹음 단추를 눌렀다. @property folderId 녹음을 넣을 폴더. */
data class RecordingRequest(val folderId: Long?)

/**
 * 녹음 단추를 누른 사실을 녹음 화면에 한 번만 전한다.
 *
 * 화면이 열렸다는 것만으로 마이크를 켜지 않기 위해서다. 다른 앱이 화면 주소를 담아 앱을 여는 것은
 * Navigation 이 걸러 주지만(2.10.2 에서 확인), 마이크를 켜는 일을 그 판정에 맡기지 않는다.
 */
@Singleton
class RecordingRequests @Inject constructor() {
    private val pending = AtomicReference<RecordingRequest?>()

    fun make(folderId: Long?) = pending.set(RecordingRequest(folderId))

    internal fun take(): RecordingRequest? = pending.getAndSet(null)
}
