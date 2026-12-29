package app.malgyeol.core.database

import android.database.SQLException
import android.util.Log
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.withoutMessage
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 화면이 시키고 잊는 고치기. 화면이 먼저 닫혀도 끝까지 저장된다.
 *
 * 저장공간이 꽉 차 적지 못하면 화면에는 고치기 전 것이 그대로 보인다.
 */
@Singleton
class RecordingEditor @Inject constructor(
    private val repository: RecordingRepository,
    private val trash: Trash,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val _justTrashed = MutableStateFlow<String?>(null)

    /** 방금 휴지통에 넣은 녹음. 어느 화면에서 지웠든 홈이 되돌리기와 함께 알리고 [acknowledgeTrashed] 로 치운다. */
    val justTrashed: StateFlow<String?> = _justTrashed.asStateFlow()

    fun rename(id: String, title: String) = run { repository.rename(id, title) }

    fun setFavorite(id: String, isFavorite: Boolean) = run { repository.setFavorite(id, isFavorite) }

    fun moveToFolder(id: String, folderId: Long?) = run { repository.moveToFolder(id, folderId) }

    fun moveToTrash(id: String) = run {
        trash.put(id)
        _justTrashed.value = id
    }

    fun restore(id: String) = run { trash.restore(id) }

    fun acknowledgeTrashed(id: String) {
        _justTrashed.compareAndSet(id, null)
    }

    /** 되살릴 수 없다. */
    fun deleteForever(id: String) = run { trash.delete(id) }

    /** 되살릴 수 없다. */
    fun emptyTrash() = run { trash.empty() }

    fun deleteMarker(id: Long) = run { repository.deleteMarker(id) }

    private fun run(edit: suspend () -> Unit) {
        scope.launch {
            try {
                edit()
            } catch (e: SQLException) {
                Log.w("Recordings", "고친 것을 적지 못했다: ${e.withoutMessage()}")
            }
        }
    }
}
