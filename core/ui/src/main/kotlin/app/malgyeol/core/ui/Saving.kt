package app.malgyeol.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 글을 적어 저장하는 창이 함께 쓰는 「저장」. 다 적은 뒤에만 닫는다.
 *
 * 적지 못하면 창도 쓰던 글도 그대로 있어 다시 누를 수 있다. 적지 못했다고 알리는 일은 적는 쪽이 한다.
 */
@Stable
class Saving internal constructor(private val scope: CoroutineScope) {
    /** 적는 중이거나 이미 적었다. 창이 닫히는 동안 다시 눌러도 두 번 적지 않는다. */
    private var isTaken = false

    /** @param write 적었으면 true. 받지 않는 글이라 창에 까닭을 보일 때도 false. */
    fun start(close: () -> Unit, write: suspend () -> Boolean) {
        if (isTaken) return
        isTaken = true
        scope.launch { if (write()) close() else isTaken = false }
    }
}

@Composable
fun rememberSaving(): Saving {
    val scope = rememberCoroutineScope()
    return remember(scope) { Saving(scope) }
}
