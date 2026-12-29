package app.malgyeol.core.inference

import java.io.Closeable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 엔진이 붙기 전까지 자리를 지킨다. 가짜 결과를 내지 않고, 열려고 하면 실패한다. */
class NotIncludedEngineProvider<E : Closeable> : EngineProvider<E> {
    override val availability: StateFlow<EngineAvailability> = MutableStateFlow(EngineAvailability.NotIncluded)

    override suspend fun open(option: EngineOption): E = error("이 앱 판에는 엔진이 들어 있지 않다")
}
