package app.malgyeol.core.database

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 화면이 시키는 고치기. 부른 화면이 먼저 닫혀도 끝까지 적는다. 적지 못하면 화면에는 고치기 전 것이 그대로 보이고
 * [EditRunner] 가 알린다.
 */
@Singleton
class RecordingEditor @Inject constructor(
    private val repository: RecordingRepository,
    private val trash: Trash,
    private val edits: EditRunner,
) {
    private val _justTrashed = MutableStateFlow<String?>(null)

    /** 방금 휴지통에 넣은 녹음. 어느 화면에서 지웠든 홈이 되돌리기와 함께 알리고 [acknowledgeTrashed] 로 치운다. */
    val justTrashed: StateFlow<String?> = _justTrashed.asStateFlow()

    /** 적었으면 true. */
    suspend fun rename(id: String, title: String): Boolean = edits.run { repository.rename(id, title) } != null

    fun setFavorite(id: String, isFavorite: Boolean) = edits.launch { repository.setFavorite(id, isFavorite) }

    fun moveToFolder(id: String, folderId: Long?) = edits.launch { repository.moveToFolder(id, folderId) }

    fun moveToTrash(id: String) = edits.launch {
        trash.put(id)
        _justTrashed.value = id
    }

    /** 되살렸으면 true. */
    suspend fun restore(id: String): Boolean = edits.run { trash.restore(id) } == true

    fun acknowledgeTrashed(id: String) {
        _justTrashed.compareAndSet(id, null)
    }

    /** 되살릴 수 없다. */
    fun deleteForever(id: String) = edits.launch { trash.delete(id) }

    /** 되살릴 수 없다. */
    fun emptyTrash() = edits.launch { trash.empty() }

    fun deleteMarker(id: Long) = edits.launch { repository.deleteMarker(id) }
}
