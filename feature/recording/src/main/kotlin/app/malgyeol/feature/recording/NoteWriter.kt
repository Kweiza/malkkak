package app.malgyeol.feature.recording

import android.database.SQLException
import android.util.Log
import app.malgyeol.core.common.withoutMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 녹음 하나에 딸린 기록(북마크, 메모, 빈 곳)을 적는다. 적지 못해도 소리를 받는 일은 계속한다. */
internal class NoteWriter(private val scope: CoroutineScope) {
    private val pending = SupervisorJob()

    fun write(note: suspend () -> Unit) {
        scope.launch(pending) {
            try {
                note()
            } catch (e: SQLException) {
                Log.w("NoteWriter", "녹음에 딸린 기록을 남기지 못했다: ${e.withoutMessage()}")
            }
        }
    }

    /** 시킨 것이 모두 끝날 때까지 기다린다. 기다리는 사이에 시킨 것도 기다린다. */
    suspend fun settle() {
        while (true) (pending.children.firstOrNull() ?: return).join()
    }
}
