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
    /** 밖에서 가져온 파일이다. 원래 압축된 소리였을 수 있어 무손실이라고 말하지 않는다. */
    val isImported: Boolean = false,
) {
    /** 소리 없이 북마크나 메모만 남은 녹음이면 false. 글로 옮길 것이 없다. */
    val hasSound: Boolean get() = durationMillis > 0
}

/**
 * 휴지통에 든 녹음.
 *
 * @property daysLeft 완전히 지워질 때까지 남은 날. 1 이면 하루가 안 남았다.
 * @property sizeBytes 완전히 지우면 비는 공간.
 */
data class TrashedRecording(val recording: Recording, val daysLeft: Int, val sizeBytes: Long)

val List<TrashedRecording>.totalBytes: Long get() = sumOf { it.sizeBytes }

/** 가져온 녹음은 `capture_profile` 이 이것으로 시작한다. */
const val IMPORT_PROFILE_PREFIX = "import="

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
    val folderId: Long? = null,
    val favoritesOnly: Boolean = false,
    val sort: RecordingSort = RecordingSort.NEWEST,
)
