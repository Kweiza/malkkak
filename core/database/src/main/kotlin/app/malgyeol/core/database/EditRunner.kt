package app.malgyeol.core.database

import android.database.SQLException
import android.util.Log
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.SpareSpace
import app.malgyeol.core.common.withoutMessage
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
 * 사람이 시킨 고치기를 DB 에 적는다. 시킨 화면이 먼저 닫혀도 끝까지 적는다. 앱이 스스로 하는 일은 [quietly] 로 적는다.
 *
 * 저장공간이 꽉 차 적지 못하면 잡아 둔 자리([SpareSpace])를 내놓고 한 번 더 적는다. 그래도 안 되면 앱은 그대로 두고
 * [hasFailed] 로 알린다. 그래서 한 번의 고치기는 도중에 멈춰도 처음부터 다시 할 수 있어야 한다. 트랜잭션 하나면 된다.
 */
@Singleton
class EditRunner @Inject constructor(
    private val spare: SpareSpace,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val _hasFailed = MutableStateFlow(false)

    /** 적지 못한 고치기가 있다. 어느 화면에서 했든 앱이 한 번 알리고 [acknowledgeFailure] 로 치운다. */
    val hasFailed: StateFlow<Boolean> = _hasFailed.asStateFlow()

    fun acknowledgeFailure() {
        _hasFailed.value = false
    }

    /** 시키고 잊는다. */
    fun launch(edit: suspend () -> Unit) {
        scope.launch { attempt(edit) }
    }

    /** 끝날 때까지 기다린다. 적지 못했으면 null. */
    suspend fun <T : Any> run(edit: suspend () -> T): T? = scope.async { attempt(edit) }.await()

    /**
     * 시킨 사람이 없는 일. 적지 못하면 null 을 돌려줄 뿐 알리지 않는다. 다음에 저절로 다시 할 일에만 쓴다.
     *
     * 잡아 둔 자리도 내놓지 않는다. 그 자리는 사람이 휴지통을 비우거나 하던 것을 멈출 때 쓴다.
     */
    suspend fun <T : Any> quietly(edit: suspend () -> T): T? = try {
        edit()
    } catch (e: SQLException) {
        Log.w(TAG, "저절로 하는 일을 적지 못했다: ${e.withoutMessage()}")
        null
    }

    private suspend fun <T : Any> attempt(edit: suspend () -> T): T? = try {
        try {
            edit()
        } catch (e: SQLException) {
            if (spare.release()) edit() else throw e
        }
    } catch (e: SQLException) {
        Log.w(TAG, "고친 것을 적지 못했다: ${e.withoutMessage()}")
        _hasFailed.value = true
        null
    }

    private companion object {
        const val TAG = "Edits"
    }
}
