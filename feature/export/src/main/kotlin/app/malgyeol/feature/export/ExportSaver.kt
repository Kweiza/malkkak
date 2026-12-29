package app.malgyeol.feature.export

import android.content.Context
import android.content.SharedPreferences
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal sealed interface SaveState {
    data object Idle : SaveState
    data object Working : SaveState
    data object Saved : SaveState
    data object Failed : SaveState

    /** 앞선 실행이 [name] 을 쓰다 앱이 꺼졌다. 고른 자리에 잘린 파일이 남아 있을 수 있다. */
    data class Interrupted(val name: String) : SaveState
}

/**
 * 고른 자리에 쓰는 일. 화면을 떠나도 끝까지 한다.
 *
 * 쓰기 전에 이름을 적어 두고 끝나면 지운다. 앱이 켜질 때 남아 있으면 그 파일은 다 쓰지 못한 것이다.
 */
@Singleton
internal class ExportSaver internal constructor(
    private val writer: ExportWriter,
    private val unfinished: SharedPreferences,
    private val scope: CoroutineScope,
) {
    @Inject constructor(writer: ExportWriter, @ApplicationContext context: Context, @ApplicationScope scope: CoroutineScope) :
        this(writer, context.getSharedPreferences("exports", Context.MODE_PRIVATE), scope)

    private val _state = MutableStateFlow(unfinished.getString(NAME, null)?.let(SaveState::Interrupted) ?: SaveState.Idle)
    val state: StateFlow<SaveState> = _state.asStateFlow()

    /** @param payload 자리를 고르는 사이에 앱이 다시 떠서 무엇을 쓰려 했는지 잊었으면 null. 어림해서 쓰지 않는다. */
    fun save(payload: ExportPayload?, target: Uri) {
        if (payload == null) {
            _state.value = SaveState.Failed
            return
        }
        if (_state.value == SaveState.Working) return
        _state.value = SaveState.Working
        // 쓰기 시작한 뒤에 적으면 그 사이에 꺼진 것을 모른다.
        unfinished.edit(commit = true) { putString(NAME, payload.name) }
        scope.launch {
            val result = try {
                writer.save(payload, target)
                SaveState.Saved
            } catch (e: IOException) {
                Log.w("Export", "내보내지 못했다: ${e.withoutMessage()}")
                SaveState.Failed
            }
            unfinished.edit(commit = true) { remove(NAME) }
            _state.value = result
        }
    }

    /** 결과를 읽었다. */
    fun acknowledge() {
        if (_state.value == SaveState.Working) return
        unfinished.edit { remove(NAME) }
        _state.value = SaveState.Idle
    }

    private companion object {
        const val NAME = "unfinished"
    }
}
