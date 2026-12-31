package app.malgyeol.core.database

import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.entity.FolderEntity
import app.malgyeol.core.database.entity.RecordingEntity
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.Gap
import app.malgyeol.core.database.model.IMPORT_PROFILE_PREFIX
import app.malgyeol.core.database.model.Marker
import app.malgyeol.core.database.model.MarkerKind
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingDetail
import app.malgyeol.core.database.model.RecordingQuery
import app.malgyeol.core.database.model.RecordingSort
import app.malgyeol.core.database.model.RecordingState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** 녹음, 폴더, 북마크의 유일한 창구. 화면과 녹음 서비스는 표를 직접 만지지 않는다. */
@Singleton
class RecordingRepository @Inject constructor(
    database: MalgyeolDatabase,
    private val session: ProcessSession,
    private val files: RecordingFiles,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val recordings = database.recordings()
    private val folders = database.folders()

    // ---- 보기 ----

    fun observe(query: RecordingQuery): Flow<List<Recording>> = recordings.observe(
        folderId = query.folderId,
        favoritesOnly = query.favoritesOnly,
        oldestFirst = query.sort == RecordingSort.OLDEST,
    ).map { rows -> rows.map(RecordingEntity::toModel) }

    /** 지워지거나 휴지통에 들어가면 null 이 나온다. */
    fun observeDetail(id: String): Flow<RecordingDetail?> = combine(
        recordings.observeOne(id),
        recordings.observeMarkers(id),
        recordings.observeGaps(id),
    ) { recording, markers, gaps ->
        recording?.let {
            RecordingDetail(
                recording = it.toModel(),
                markers = markers.map { row -> Marker(row.id, row.positionMillis, row.kind, row.text) },
                gaps = gaps.map { row -> Gap(row.positionMillis, row.lostMillis, row.kind) },
            )
        }
    }

    /** 지워지거나 휴지통에 들어갈 때까지 기다린다. 그 녹음으로 하던 일은 이때 멈춘다. */
    suspend fun awaitRemoved(id: String) {
        recordings.observeOne(id).first { it == null }
    }

    /** 휴지통에 들어 있거나 완전히 지우는 중인 녹음의 id. */
    fun observeRemoved(): Flow<Set<String>> = recordings.observeRemoved().map(List<String>::toSet)

    fun observeFolders(): Flow<List<Folder>> =
        folders.observe().map { rows -> rows.map { Folder(it.id, it.name, it.recordingCount) } }

    // ---- 녹음하는 동안 ----

    /** 파일을 만들기 전에 부른다. 행이 먼저 있어야 앱이 죽었을 때 제목과 폴더까지 되살아난다. */
    suspend fun begin(recording: NewRecording) = recordings.insert(recording.toEntity(session.id))

    suspend fun setInput(id: String, inputName: String?, profile: String) = recordings.setInput(id, inputName, profile)

    suspend fun addMarker(recordingId: String, positionMillis: Long, kind: MarkerKind, text: String?, now: Long) =
        recordings.addMarker(recordingId, positionMillis, kind, text, now)

    /** 녹음하면서 쓴 메모를 적는다. [startedAt] 에 쓰기 시작한 메모가 이미 있으면 글만 바꾸므로, 여러 번 불러도 하나다. */
    suspend fun saveMemo(recordingId: String, positionMillis: Long, startedAt: Long, text: String) =
        recordings.saveMemo(recordingId, positionMillis, startedAt, text)

    suspend fun addGap(recordingId: String, gap: Gap) =
        recordings.addGap(recordingId, gap.positionMillis, gap.lostMillis, gap.kind)

    suspend fun finish(id: String, durationMillis: Long, sizeBytes: Long, isRecovered: Boolean = false) =
        recordings.markSaved(id, durationMillis, sizeBytes, isRecovered)

    /**
     * 녹음을 끝맺는다. 소리가 한 표본도 없으면 사람이 적은 북마크나 메모가 있을 때만 남기고, 없으면 흔적을 모두 지운다.
     *
     * @return 남겼으면 true.
     */
    suspend fun finishOrDiscard(id: String, frames: Long, durationMillis: Long, sizeBytes: Long, isRecovered: Boolean = false): Boolean {
        val isKept = frames > 0 || recordings.markerCount(id) > 0
        if (isKept) finish(id, durationMillis, sizeBytes, isRecovered) else delete(id)
        return isKept
    }

    // ---- 복구 ----

    /** 이 프로세스가 아닌 곳에서 시작해 끝맺지 못한 녹음. 휴지통에 있는 동안은 빠졌다가 꺼내면 나온다. */
    fun observeUnfinished(): Flow<List<Recording>> =
        recordings.observeLeftBy(RecordingState.RECORDING, session.id).map { rows -> rows.map(RecordingEntity::toModel) }

    /** 휴지통에 있는 것까지. */
    suspend fun knownIds(): Set<String> = recordings.ids().toSet()

    // ---- 정리 ----

    suspend fun rename(id: String, title: String) = recordings.setTitle(id, title.trim())

    suspend fun setFavorite(id: String, isFavorite: Boolean) = recordings.setFavorite(id, isFavorite)

    suspend fun moveToFolder(id: String, folderId: Long?) = recordings.setFolder(id, folderId)

    /** 녹음 파일과 딸린 기록을 모두 지운다. 되살릴 수 없다. 사용자가 지운 녹음은 [Trash] 에 먼저 넣는다. */
    suspend fun delete(id: String) = withContext(io) {
        recordings.condemn(id)
        // 치우지 못한 파일이 있으면 행을 남겨 다음에 다시 한다. 행만 지우면 남은 파일이 새 녹음으로 되살아난다.
        // 행은 맨 나중이다. 저장공간이 꽉 찼을 때는 파일이 비운 자리가 있어야 DB 에 적을 수 있다.
        if (files.markDeleted(id) && files.purge(id)) recordings.delete(id)
    }

    /** 완전히 지우기로 한 녹음을 모두 지운다. 지우기로 한 것은 DB 에 먼저 적혀 있으므로, 어디서 죽든 다시 부르면 이어서 한다. */
    suspend fun finishDeleting() = withContext(io) { (recordings.condemned() + files.deletedIds()).forEach { delete(it) } }

    suspend fun deleteMarker(id: Long) = recordings.deleteMarker(id)

    suspend fun folderIdOf(name: String): Long? = folders.idOf(name.trim())

    /** 같은 이름이 이미 있으면 그 폴더를 돌려준다. */
    suspend fun createFolder(name: String, now: Long): Long {
        val trimmed = name.trim()
        return folders.idOf(trimmed) ?: folders.insert(FolderEntity(name = trimmed, createdAt = now))
    }

    /** 다른 폴더가 이미 쓰는 이름이면 바꾸지 않고 false. */
    suspend fun renameFolder(id: Long, name: String): Boolean {
        val trimmed = name.trim()
        val owner = folders.idOf(trimmed)
        if (owner != null && owner != id) return false
        folders.rename(id, trimmed)
        return true
    }

    /** 폴더만 없어지고 녹음은 「폴더 없음」으로 남는다. */
    suspend fun deleteFolder(id: Long) = folders.delete(id)
}

private fun NewRecording.toEntity(captureSession: String) = RecordingEntity(
    id = id,
    title = title,
    createdAt = createdAt,
    state = RecordingState.RECORDING,
    captureSession = captureSession,
    folderId = folderId,
    sampleRateHz = sampleRateHz,
    channels = channels,
)

internal fun RecordingEntity.toModel() = Recording(
    id = id,
    title = title,
    createdAt = createdAt,
    durationMillis = durationMillis,
    sizeBytes = sizeBytes,
    state = state,
    isRecovered = isRecovered,
    isFavorite = isFavorite,
    folderId = folderId,
    sampleRateHz = sampleRateHz,
    channels = channels,
    inputName = inputName,
    isImported = captureProfile?.startsWith(IMPORT_PROFILE_PREFIX) == true,
)
