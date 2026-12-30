package app.malgyeol.core.modelmanager.install

import kotlin.time.Duration.Companion.nanoseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 급한 일이 없을 때 [work] 를 한다. 하는 도중에 급한 일이 생기면 취소하고, 지나가면 다시 부른다.
 *
 * @param isUrgent 모으기 시작하면 지금 값부터 나오고, 끝나지 않아야 한다
 * @param onWait 기다리게 될 때마다 부른다. 하던 [work] 는 다 물러난 뒤다
 */
internal suspend fun <T : Any> yieldingTo(isUrgent: Flow<Boolean>, onWait: suspend () -> Unit, work: suspend () -> T): T {
    while (true) {
        untilUrgent(isUrgent, work)?.let { return it }
        onWait()
        isUrgent.first { !it }
    }
}

/** 급한 일이 있으면 [nanos] 동안 쉰다. 쉬는 사이에 끝나면 곧바로 돌아온다. */
internal suspend fun restWhileUrgent(isUrgent: Flow<Boolean>, nanos: Long) {
    if (nanos > 0) withTimeoutOrNull(nanos.nanoseconds) { isUrgent.first { !it } }
}

/**
 * 급한 일이 있으면 [work] 를 하지 않거나 하다가 취소하고 null 을 돌려준다. 그때도 [work] 가 다 물러난 뒤에 돌아온다.
 *
 * 취소한 순간에 [work] 가 이미 끝까지 갔으면 그 결과를 돌려준다. 한 일을 하지 않은 것으로 치지 않는다.
 */
internal suspend fun <T : Any> untilUrgent(isUrgent: Flow<Boolean>, work: suspend () -> T): T? = coroutineScope {
    if (isUrgent.first()) return@coroutineScope null
    var isYielding = false
    var finished: T? = null
    val working = async { work().also { finished = it } }
    val watch = launch {
        isUrgent.first { it }
        isYielding = true
        working.cancel()
    }
    try {
        working.await()
    } catch (e: CancellationException) {
        if (!isYielding) throw e
        finished
    } finally {
        watch.cancel()
    }
}
