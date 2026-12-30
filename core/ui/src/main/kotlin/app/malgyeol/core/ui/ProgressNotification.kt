package app.malgyeol.core.ui

import android.app.Notification
import android.app.NotificationManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate

/** 오래 걸리는 일의 진행 알림 하나. 처음 것은 서비스나 시스템의 작업이 올리고, 여기서는 같은 자리([id])를 이어서 고친다. */
class ProgressNotification(private val manager: NotificationManager, private val id: Int) {
    private var followers = 0

    /**
     * 취소될 때까지 [states] 를 따라 고친다. 따라가던 것이 모두 그치면 알림을 거둔다.
     *
     * 일이 끝나면 시스템이 거두지만, 바로 그때 고친 것은 새 알림으로 다시 올라와 아무도 거두지 않는다. 한 알림을 함께 쓰는 일이
     * 겹쳐 돌 때 먼저 끝난 쪽이 거두면, 남은 쪽이 다음에 고칠 때까지 알림이 사라진다.
     */
    suspend fun <T> follow(states: Flow<T>, build: (T) -> Notification) {
        synchronized(this) { followers++ }
        try {
            states.conflate().collect {
                manager.notify(id, build(it))
                // 쉬는 동안의 것은 마지막 하나만 온다. 자주 바꾸면 시스템이 버리고, 알림을 그리느라 하던 일도 느려진다.
                delay(EVERY_MILLIS)
            }
        } finally {
            synchronized(this) { if (--followers == 0) manager.cancel(id) }
        }
    }

    private companion object {
        const val EVERY_MILLIS = 1_000L
    }
}
