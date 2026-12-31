package app.malgyeol.core.processing

import android.content.Context
import android.os.PowerManager
import app.malgyeol.core.common.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.shareIn

/**
 * 계산을 쉬어야 할 만큼 뜨거운지 본다. CPU 와 NPU, 전사와 화자 나누기가 모두 이것 하나로 쉰다.
 *
 * 앱은 표면 온도를 직접 읽을 수 없다. 대신 발열 단계 3 까지 남은 여유를 묻는다(0 이면 멀고 1 이면 단계 3 이다).
 */
@Singleton
internal class HeatMonitor @Inject constructor(
    @ApplicationContext context: Context,
    @ApplicationScope scope: CoroutineScope,
) {
    private val power = context.getSystemService(PowerManager::class.java)

    /** 모으기 시작하면 지금 값부터 나온다. 너무 자주 물으면 기기가 답하지 않으므로 여럿이 모아도 한 번만 묻는다. */
    val isHot: Flow<Boolean> = isHot(status(), headroom())
        .shareIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)

    private fun status(): Flow<Int> = callbackFlow {
        val listener = PowerManager.OnThermalStatusChangedListener { trySend(it) }
        trySend(power.currentThermalStatus)
        power.addThermalStatusListener(Executor(Runnable::run), listener)
        awaitClose { power.removeThermalStatusListener(listener) }
    }.conflate()

    private fun headroom(): Flow<Float> = flow {
        while (true) {
            emit(power.getThermalHeadroom(0))
            delay(ASK_EVERY)
        }
    }

    private companion object {
        val ASK_EVERY = 5.seconds
    }
}

/** 발열 단계가 3 이거나 여유가 얼마 남지 않았다. 둘은 따로 본다. 단계 때문에 쉬었으면 단계가 내려가는 대로 잇는다. */
internal fun isHot(status: Flow<Int>, headroom: Flow<Float>): Flow<Boolean> =
    combine(status, headroom.trusted().isWarm()) { level, isWarm -> level >= PowerManager.THERMAL_STATUS_SEVERE || isWarm }
        .distinctUntilChanged()

/**
 * 답하지 않은 때(NaN)에는 앞의 값을 쓰되 [TRUST_LAST] 번까지만이다. 그 뒤로는 null 이고 발열 단계로만 쉰다. 뜨거울 때의 값을 마냥
 * 믿으면 식어도 잇지 못한다.
 */
internal fun Flow<Float>.trusted(): Flow<Float?> = flow {
    var last: Float? = null
    var unanswered = 0
    collect { answer ->
        unanswered = if (answer.isNaN()) unanswered + 1 else 0
        if (unanswered == 0) last = answer else if (unanswered > TRUST_LAST) last = null
        emit(last)
    }
}

/**
 * 여유가 [REST_AT] 에 이르면 쉬고 [GO_ON_AT] 아래로 식으면 잇는다. 둘 사이에서는 하던 대로 한다.
 *
 * 여유는 30도에 1 씩 오른다. 그래서 0.97 은 단계 3 보다 0.9도, 0.94 는 1.8도 아래다. 단계 3 이 45도인 S24 Ultra 에서는 44도와 43도쯤이다.
 * 단계 3 을 기다리지 않는 것은 쉬기로 한 뒤에도 돌던 묶음 때문에 1도쯤까지 더 오르고, 단계 3 에 한번 닿으면 42~43도로 식어야 풀리기 때문이다.
 * 잇는 자리를 더 낮추면 덜 자주 쉬지만, 식을수록 느리게 식어 쉬는 시간을 모두 더하면 길어진다.
 */
internal fun Flow<Float?>.isWarm(): Flow<Boolean> =
    runningFold(false) { wasWarm, headroom -> headroom != null && headroom >= if (wasWarm) GO_ON_AT else REST_AT }.drop(1)

private const val REST_AT = 0.97f
private const val GO_ON_AT = 0.94f

/** 5초마다 물으므로 1분이다. */
private const val TRUST_LAST = 12
