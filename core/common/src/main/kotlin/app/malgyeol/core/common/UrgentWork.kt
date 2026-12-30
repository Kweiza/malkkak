package app.malgyeol.core.common

import kotlinx.coroutines.flow.Flow

/**
 * 파일을 오래 읽고 쓰는 일이 비켜 주어야 하는 급한 일. 그것이 무엇인지는 비켜 주는 쪽이 모르고, 앱이 이어 준다.
 *
 * @property isRunning 모으기 시작하면 지금 값부터 나오고, 끝나지 않는다
 */
class UrgentWork(val isRunning: Flow<Boolean>)

/** 멈추면 안 되어 늦추기만 하는 일이 급한 일이 있는 동안 1초에 옮기는 양의 위끝. */
const val URGENT_BYTES_PER_SECOND = 20_000_000L
