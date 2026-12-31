package app.malgyeol.core.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * 서비스에 온 시작 요청을 빠짐없이 처리한 뒤에 서비스를 끝낸다.
 *
 * 시스템은 `onStartCommand` 를 메인 스레드에 배달하기 전에 이미 새 번호를 매긴다. 그 사이에는
 * `stopSelfResult` 가 늘 거절하는데, 그 답만 보고 곧바로 되풀이하면 메인 스레드를 놓지 않아 배달도
 * 영영 오지 않는다(ANR). 그래서 거절당하면 다음 번호가 올 때까지 기다린다.
 */
class StartRequests {
    private val lastId = MutableStateFlow(0)

    /** `onStartCommand` 가 받은 번호. */
    fun onReceived(startId: Int) {
        lastId.value = startId
    }

    /**
     * @param work 그때까지 온 일을 모두 한다.
     * @param stopSelfResult 받은 번호가 시스템이 매긴 마지막 번호일 때만 서비스를 끝내고 true 를 준다.
     */
    suspend fun handleAll(stopSelfResult: (startId: Int) -> Boolean, work: suspend () -> Unit) {
        while (true) {
            val handled = lastId.value
            work()
            if (stopSelfResult(handled)) return
            lastId.first { it != handled }
        }
    }
}
