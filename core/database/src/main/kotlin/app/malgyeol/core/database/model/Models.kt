package app.malgyeol.core.database.model

data class Folder(val id: Long, val name: String, val recordingCount: Int)

data class Recording(
    val id: String,
    val title: String,
    val createdAt: Long,
    val durationMillis: Long,
    val sizeBytes: Long,
    val state: RecordingState,
    val isRecovered: Boolean,
    val isFavorite: Boolean,
    val folderId: Long?,
    val sampleRateHz: Int,
    val channels: Int,
    val inputName: String?,
)

data class Marker(val id: Long, val positionMillis: Long, val kind: MarkerKind, val text: String?)

data class Gap(val positionMillis: Long, val lostMillis: Long, val kind: GapKind)

/** 재생 화면이 한 번에 보는 것. */
data class RecordingDetail(val recording: Recording, val markers: List<Marker>, val gaps: List<Gap>)

/** 마이크를 열기 전에 정해지는 것. */
data class NewRecording(
    val id: String,
    val title: String,
    val createdAt: Long,
    val folderId: Long?,
    val sampleRateHz: Int,
    val channels: Int,
)

enum class RecordingSort { NEWEST, OLDEST }

data class RecordingQuery(
    val titleContains: String = "",
    val folderId: Long? = null,
    val favoritesOnly: Boolean = false,
    val sort: RecordingSort = RecordingSort.NEWEST,
)
