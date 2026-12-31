package app.malgyeol.core.processing

import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.model.PauseReason
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.transformWhile

/**
 * 처리가 쉬어 가는 자리. 쉴 까닭이 있는 동안 붙잡아 두고 쉰다고 적는다. 목록과 결과 화면과 알림은 그 적은 것을 보고 바뀐다.
 *
 * @param quietFor 하던 중에 뜨거워 쉬는 것은 이보다 길어질 때만 적는다. 대개 그 안에 끝나는데 그때마다 적으면 「전사 중」과 「쉬는 중」을
 *   오가 고장 난 것처럼 보인다. 짧은 것까지 센 값은 진단에 있다([app.malgyeol.core.processing.measure.EngineMeter]).
 */
class RestStop internal constructor(
    private val repository: ProcessingRepository,
    private val gate: ProcessingGate,
    private val quietFor: Duration,
) {
    @Inject constructor(repository: ProcessingRepository, gate: ProcessingGate) : this(repository, gate, QUIET_FOR)

    /**
     * 엔진을 열기 전에 부른다. 하는 일이 없는데 「전사 중」이라고 둘 수 없어 쉬면 바로 적는다.
     *
     * @param mayBePaused 쉬다가 끊긴 뒤다. 쉴 까닭이 그새 사라졌어도 쉰다고 적어 둔 것을 되돌린다.
     */
    suspend fun beforeOpening(runId: Long, mayBePaused: Boolean) = rest(runId, mayBePaused, Duration.ZERO)

    /** 조각을 하나 풀 때마다 부른다. 돌아오지 않는 동안에는 엔진도 쉰다. */
    suspend fun betweenSteps(runId: Long) = rest(runId, mayBePaused = false, quietFor)

    /** 뜨겁거나 녹음하는 동안 기다린다. 배터리가 모자라면 기다리지 않고 [NeedsChargerException] 으로 물러난다. */
    private suspend fun rest(runId: Long, mayBePaused: Boolean, tellAfter: Duration) {
        var isTold = mayBePaused
        gate.blockedBy.transformWhile { emit(it); it != null }.collectLatest { reason ->
            if (reason == PauseReason.CHARGER) throw NeedsChargerException()
            // 다른 까닭으로 쉰다고 적어 두었으면 틀린 까닭을 남겨 두지 않는다.
            if (reason == PauseReason.HEAT && !isTold) delay(tellAfter)
            if (reason != null) {
                isTold = true // 적다가 끊겨도 되돌린다.
                repository.pause(runId, reason, now())
            } else if (isTold) {
                repository.unpause(runId, now())
            }
        }
    }

    private fun now() = System.currentTimeMillis()

    private companion object {
        /** S24 Ultra 에서 NPU 로 전사하다 쉬면 1도 식는 데 대개 30초쯤이다. */
        val QUIET_FOR = 1.minutes
    }
}

/** 배터리가 모자란다. 충전기를 꽂을 때까지 미룬다. */
internal class NeedsChargerException : Exception()
