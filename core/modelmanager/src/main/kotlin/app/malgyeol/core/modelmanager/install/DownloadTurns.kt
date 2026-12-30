package app.malgyeol.core.modelmanager.install

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * 내려받기의 차례. 한 번에 하나씩 한다. 함께 받으면 연결을 나눠 써 둘 다 늦게 끝난다.
 *
 * 앱에 있어야 하는 모델이 먼저다. 없어도 되는 모델은 받던 중이어도 멈추고 비켜 준다. 여럿을 함께 맡기면 어느 것부터 띄울지는
 * 시스템이 정해서, 맡기는 차례만으로는 지킬 수 없다.
 */
internal class DownloadTurns {
    private val turn = Mutex()

    /** 앱에 있어야 하는 모델 가운데 차례를 기다리거나 받고 있는 것의 수. */
    private val urgent = MutableStateFlow(0)

    /**
     * @param onWait 차례를 기다리게 될 때마다 부른다
     * @param download 비켜 주면 취소되고, 차례가 돌아오면 다시 불린다. 받은 데서 이어 가야 한다
     */
    suspend fun <T : Any> take(isOptional: Boolean, onWait: () -> Unit, download: suspend () -> T): T {
        if (isOptional) return takeWhenFree(onWait, download)
        urgent.update { it + 1 }
        try {
            return hold(onWait, download)
        } finally {
            urgent.update { it - 1 }
        }
    }

    private suspend fun <T : Any> takeWhenFree(onWait: () -> Unit, download: suspend () -> T): T {
        while (true) {
            if (urgent.value > 0) {
                onWait()
                urgent.first { it == 0 }
            }
            hold(onWait) { untilUrgent(download) }?.let { return it }
        }
    }

    private suspend fun <T> hold(onWait: () -> Unit, action: suspend () -> T): T {
        if (!turn.tryLock()) {
            onWait()
            turn.lock()
        }
        return try {
            action()
        } finally {
            turn.unlock()
        }
    }

    /** 비켜 주느라 그만두었으면 null. 그때도 [download] 가 다 물러난 뒤에 돌아온다. */
    private suspend fun <T : Any> untilUrgent(download: suspend () -> T): T? = coroutineScope {
        var isYielding = false
        val work = async { download() }
        val watch = launch {
            urgent.first { it > 0 }
            isYielding = true
            work.cancel()
        }
        try {
            work.await()
        } catch (e: CancellationException) {
            if (!isYielding) throw e
            null
        } finally {
            watch.cancel()
        }
    }
}
