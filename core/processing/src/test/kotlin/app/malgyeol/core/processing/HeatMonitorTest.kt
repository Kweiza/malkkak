package app.malgyeol.core.processing

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Test

class HeatMonitorTest {
    @Test
    fun `발열 단계가 3 이면 쉬고, 여유가 쉴 만큼이 아니었으면 단계가 내려가는 대로 잇는다`() = runBlocking<Unit> {
        val status = MutableStateFlow(0)
        val next = ArrayDeque(listOf(3, 2))
        // 쉬는 자리와 잇는 자리 사이에 머무는 기기다. 단계 때문에 쉰 것까지 여유로 풀면 영영 잇지 못한다.
        val said = isHot(status, flowOf(0.95f)).onEach { next.removeFirstOrNull()?.let { status.value = it } }.take(3).toList()
        assertThat(said).containsExactly(false, true, false).inOrder()
    }

    @Test
    fun `여유로는 단계 3 보다 1도쯤 아래에서 쉬고, 1도쯤 식은 뒤에 잇는다`() = runBlocking<Unit> {
        // 같은 0.95 여도 오르는 길이면 하고 내려오는 길이면 쉰다.
        val headrooms = flowOf(0.84f, 0.95f, 0.97f, 0.99f, 0.95f, 0.94f, 0.93f, 0.95f)
        assertThat(headrooms.isWarm().toList()).containsExactly(false, false, true, true, true, true, false, false).inOrder()
        // 여유를 알려 주지 않으면 이것으로는 쉬지 않는다.
        assertThat(flowOf(0.99f, null, 0.95f).isWarm().toList()).containsExactly(true, false, false).inOrder()
    }

    @Test
    fun `여유를 묻는 데 잠깐 답이 없으면 앞의 값을 쓰고, 오래 없으면 버린다`() = runBlocking<Unit> {
        val silence = List(12) { Float.NaN }
        val answers = listOf(Float.NaN, 0.95f) + silence + 0.94f + silence + Float.NaN + 0.5f
        assertThat(answers.asFlow().trusted().toList())
            .isEqualTo(listOf(null, 0.95f) + List(12) { 0.95f } + 0.94f + List(12) { 0.94f } + null + 0.5f)
    }
}
