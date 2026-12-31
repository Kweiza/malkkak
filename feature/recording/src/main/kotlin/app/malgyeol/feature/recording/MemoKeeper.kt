package app.malgyeol.feature.recording

import app.malgyeol.core.audio.recorder.Memo
import app.malgyeol.core.common.Edits
import app.malgyeol.core.database.RecordingRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 녹음하면서 쓰는 메모를 적는다. 메모를 적는 자리는 여기뿐이다.
 *
 * 다 적을 때까지 쥐고 있으므로, 적지 못한 채 녹음이 끝나도 쓰던 글이 남는다. 「저장」과 녹음의 끝이 겹쳐 두 번 적어도
 * 메모는 하나다([RecordingRepository.saveMemo]).
 */
class MemoKeeper @Inject constructor(private val repository: RecordingRepository, private val edits: Edits) {
    private val writing = Mutex()
    private val _held = MutableStateFlow<Memo?>(null)
    val held: StateFlow<Memo?> = _held.asStateFlow()

    fun hold(memo: Memo?) {
        _held.value = memo
    }

    /** 쥐고 있는 것을 적고 놓는다. 빈 메모는 남기지 않는다. @return 적지 못했으면 false. 그대로 쥐고 있다. */
    suspend fun flush(): Boolean = edits.run {
        // 겹쳐 불려도 차례로, 그때 쥔 글을 적는다. 앞서 읽은 글이 늦게 적혀 새 글을 덮지 않는다.
        writing.withLock {
            _held.value?.let { memo ->
                if (memo.text.isNotBlank()) repository.saveMemo(memo.recordingId, memo.positionMillis, memo.startedAtMillis, memo.text.trim())
                // 적는 사이에 글을 더 썼으면 놓지 않는다.
                _held.compareAndSet(memo, null)
            }
            Unit
        }
    } != null
}
