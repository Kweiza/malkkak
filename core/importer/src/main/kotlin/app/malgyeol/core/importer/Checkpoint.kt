package app.malgyeol.core.importer

import app.malgyeol.core.common.URGENT_BYTES_PER_SECOND
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking

/**
 * 파일을 읽고 푸는 블로킹 코드가 조각마다 들르는 자리. 그만두었으면 예외를 던지고, 급한 일이 있으면 비켜 준다.
 *
 * @param onRest 쉬기 시작하면 true, 다시 하면 false 로 부른다. 쉬다가 그만두면 false 는 오지 않는다.
 */
internal class Checkpoint(
    private val work: Job,
    private val isUrgent: StateFlow<Boolean>,
    private val onRest: (Boolean) -> Unit,
) {
    fun checkActive() = work.ensureActive()

    /** 급한 일이 끝날 때까지 돌아오지 않는다. 부른 쪽이 파일과 해독기를 쥔 채로 멈추므로 그 자리부터 이어진다. */
    fun rest() {
        checkActive()
        if (!isUrgent.value) return
        onRest(true)
        runBlocking(work) { isUrgent.first { !it } }
        onRest(false)
    }

    /** 방금 옮긴 [bytes] 만큼 늦춘다. 보내 주는 쪽이 기다리다 끊을 수 있어 멈추면 안 될 때 쓴다. */
    fun slowDown(bytes: Int) {
        if (isUrgent.value) TimeUnit.NANOSECONDS.sleep(bytes * NANOS_PER_SECOND / URGENT_BYTES_PER_SECOND)
        checkActive() // 부른 쪽은 곧바로 다음 것을 기다리는 읽기에 들어간다. 자는 동안 그만둔 것도 여기서 본다.
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L
    }
}

/** [work] 를 하는 동안 [isUrgent] 를 지켜본다. */
internal suspend fun <T> withCheckpoint(
    isUrgent: Flow<Boolean>,
    onRest: (Boolean) -> Unit,
    work: suspend (Checkpoint) -> T,
): T = coroutineScope {
    val watch = Job(coroutineContext.job)
    try {
        work(Checkpoint(coroutineContext.job, isUrgent.stateIn(this + watch), onRest))
    } finally {
        watch.cancel()
    }
}
