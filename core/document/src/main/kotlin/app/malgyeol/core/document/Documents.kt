package app.malgyeol.core.document

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.edit
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.withoutMessage
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal sealed interface SaveState {
    data object Idle : SaveState

    /** 하던 것이 끝날 때까지 새로 시작하지 않는다. */
    sealed interface Busy : SaveState

    /** 저장하거나 공유할 것을 파일로 굳히는 중. */
    data object Preparing : Busy

    /** 굳혔다. 화면이 이것을 보면 저장할 자리를 고르러 간다. */
    data class Ready(val document: Document.Stored) : Busy
    data object Asking : Busy
    data object Writing : Busy

    /** 사용자가 읽을 때까지 남는 결과. */
    sealed interface Notice : SaveState
    data object Saved : Notice
    data object Failed : Notice
    data object NotPrepared : Notice

    /** 앞선 실행이 [name] 을 쓰다 앱이 꺼졌다. 고른 자리에 잘린 파일이 남아 있을 수 있다. */
    data class Interrupted(val name: String) : Notice
}

/**
 * 파일을 앱 밖으로 내보내는 길. 어느 화면이든 [save] 만 부르면, 자리를 고르고 결과를 알리는 일은 [DocumentHost] 가 한다.
 * 고른 자리에 쓰는 일은 화면을 떠나도 끝까지 한다.
 *
 * 쓰기 전에 이름을 적어 두고 끝나면 지운다. 앱이 켜질 때 남아 있으면 그 파일은 다 쓰지 못한 것이다.
 */
@Singleton
class Documents @Inject constructor(
    private val writer: DocumentWriter,
    @ApplicationContext context: Context,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val unfinished = context.getSharedPreferences("exports", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(unfinished.getString(NAME, null)?.let(SaveState::Interrupted) ?: SaveState.Idle)
    internal val state: StateFlow<SaveState> = _state.asStateFlow()

    /** 내보낼 것을 만들거나, 자리를 고르거나, 쓰는 중. 그동안은 새로 시작하지 않으니 단추를 막아 둔다. */
    val isBusy: Flow<Boolean> = state.map { it is SaveState.Busy }.distinctUntilChanged()

    /**
     * [document] 를 저장할 자리를 고르러 간다. 고르는 사이에 내용이 바뀌거나 화면을 돌리거나 앱이 꺼졌다 떠도 누른 때의 것을 쓰게,
     * 먼저 굳힌다. 돌아와서 다시 만들면 메모만 담는다고 보고 고른 파일에 전사한 글까지 들어갈 수 있다.
     */
    suspend fun save(document: Document) {
        prepare(document) { SaveState.Ready(it) }
    }

    /** [document] 를 파일로 굳혀 공유 창을 여는 [open] 에 건넨다. 창이 둘 뜨지 않게, 다 열 때까지 바쁜 것으로 친다. */
    suspend fun share(document: Document, open: suspend (Document.Stored) -> Unit) = prepare(document) {
        open(it)
        SaveState.Idle
    }

    private suspend fun prepare(document: Document, next: suspend (Document.Stored) -> SaveState) {
        val before = _state.value
        if (before is SaveState.Busy || !_state.compareAndSet(before, SaveState.Preparing)) return
        var after: SaveState = SaveState.Idle // 굳히다 취소되면 없던 일이 된다.
        try {
            after = next(writer.store(document))
        } catch (e: IOException) {
            Log.w("Document", "내보낼 것을 만들지 못했다: ${e.withoutMessage()}")
            after = SaveState.NotPrepared
        } finally {
            _state.value = after
        }
    }

    /** 자리를 고르러 간다. 다른 화면이 먼저 갔으면 false. */
    internal fun onAsk(ready: SaveState.Ready): Boolean = _state.compareAndSet(ready, SaveState.Asking)

    /**
     * 자리를 고르게 할 화면이 사라졌다. 남겨 두면 다음에 앱을 열자마자 난데없이 자리를 묻거나, 다시는 저장하지 못한다.
     * 이미 고르러 갔으면 굳힌 것은 둔다. 「활동 유지 안 함」 이면 다시 뜬 화면이 고른 자리를 받는다.
     */
    internal fun onHostGone() {
        val before = _state.value
        if (before !is SaveState.Ready && before != SaveState.Asking) return
        if (_state.compareAndSet(before, SaveState.Idle) && before is SaveState.Ready) forget(before.document)
    }

    private fun forget(document: Document.Stored) = scope.launch { writer.forget(document) }

    /** @param target 고르지 않고 돌아왔으면 null. */
    internal fun onAnswer(asked: AskedDocument, target: Uri?) {
        if (target == null) {
            _state.compareAndSet(SaveState.Asking, SaveState.Idle)
            forget(asked.document)
            return
        }
        _state.value = SaveState.Writing
        // 쓰기 시작한 뒤에 적으면 그 사이에 꺼진 것을 모른다.
        unfinished.edit(commit = true) { putString(NAME, asked.document.name) }
        scope.launch {
            val result = try {
                writer.save(asked, target)
                SaveState.Saved
            } catch (e: IOException) {
                Log.w("Document", "내보내지 못했다: ${e.withoutMessage()}")
                SaveState.Failed
            }
            unfinished.edit(commit = true) { remove(NAME) }
            _state.value = result
        }
    }

    /** 결과를 읽었다. */
    internal fun acknowledge() {
        val notice = _state.value as? SaveState.Notice ?: return
        unfinished.edit { remove(NAME) }
        _state.compareAndSet(notice, SaveState.Idle)
    }

    private companion object {
        const val NAME = "unfinished"
    }
}
