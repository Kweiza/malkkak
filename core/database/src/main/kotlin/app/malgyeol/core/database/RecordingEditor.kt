package app.malgyeol.core.database

import app.malgyeol.core.common.ApplicationScope
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 화면이 시키고 잊는 고치기. 화면이 먼저 닫혀도 끝까지 저장된다. */
class RecordingEditor @Inject constructor(
    private val repository: RecordingRepository,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    fun rename(id: String, title: String) = run { repository.rename(id, title) }

    fun setFavorite(id: String, isFavorite: Boolean) = run { repository.setFavorite(id, isFavorite) }

    fun moveToFolder(id: String, folderId: Long?) = run { repository.moveToFolder(id, folderId) }

    fun delete(id: String) = run { repository.delete(id) }

    fun deleteMarker(id: Long) = run { repository.deleteMarker(id) }

    private fun run(edit: suspend () -> Unit) {
        scope.launch { edit() }
    }
}
