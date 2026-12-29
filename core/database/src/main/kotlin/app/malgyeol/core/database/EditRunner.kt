package app.malgyeol.core.database

import android.database.SQLException
import android.util.Log
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.Edits
import app.malgyeol.core.common.SpareSpace
import app.malgyeol.core.common.withoutMessage
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 저장공간이 없어 적지 못했다. 앱에 넣은 SQLite 는 까닭을 글로만 준다. 13 은 SQLITE_FULL 이다. */
val SQLException.isDiskFull: Boolean get() = message.orEmpty().startsWith("Error code: 13,")

/**
 * 앱에 하나뿐인 [Edits]. DB 와 설정 파일에 적지 못한 것을 한곳에서 받는다.
 *
 * 저장공간이 꽉 차 적지 못하면 잡아 둔 자리([SpareSpace])를 내놓고 한 번 더 적는다. 그래도 안 되면 앱은 그대로 두고
 * [hasFailed] 로 알린다. DB 에서는 고치기 하나가 트랜잭션 하나면 된다.
 */
@Singleton
class EditRunner @Inject constructor(
    private val spare: SpareSpace,
    @param:ApplicationScope private val scope: CoroutineScope,
) : Edits {
    private val _hasFailed = MutableStateFlow(false)

    /** 적지 못한 고치기가 있다. 어느 화면에서 했든 앱이 한 번 알리고 [acknowledgeFailure] 로 치운다. */
    val hasFailed: StateFlow<Boolean> = _hasFailed.asStateFlow()

    fun acknowledgeFailure() {
        _hasFailed.value = false
    }

    override fun launch(edit: suspend () -> Unit) {
        scope.launch { attempt(edit) }
    }

    override suspend fun <T : Any> run(edit: suspend () -> T): T? = scope.async { attempt(edit) }.await()

    override suspend fun <T : Any> quietly(edit: suspend () -> T): T? = write(edit).getOrElse { e ->
        Log.w(TAG, "저절로 하는 일을 적지 못했다: ${e.withoutMessage()}")
        null
    }

    private suspend fun <T : Any> attempt(edit: suspend () -> T): T? {
        var written = write(edit)
        if (written.isFailure && spare.release()) written = write(edit)
        return written.getOrElse { e ->
            Log.w(TAG, "고친 것을 적지 못했다: ${e.withoutMessage()}")
            _hasFailed.value = true
            null
        }
    }

    /** 적지 못한 것만 결과로 바꾼다. DB 는 [SQLException] 을, 설정 파일은 [IOException] 을 낸다. */
    private suspend fun <T : Any> write(edit: suspend () -> T): Result<T> = try {
        Result.success(edit())
    } catch (e: SQLException) {
        Result.failure(e)
    } catch (e: IOException) {
        Result.failure(e)
    }

    private companion object {
        const val TAG = "Edits"
    }
}
