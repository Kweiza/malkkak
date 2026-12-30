package app.malgyeol.core.modelmanager

import kotlinx.coroutines.flow.Flow

/**
 * 모델 파일을 읽어 확인하는 일보다 급한 일. 그것이 무엇인지는 이 모듈이 모르고, 앱이 이어 준다.
 *
 * @property isRunning 모으기 시작하면 지금 값부터 나오고, 끝나지 않는다
 */
class UrgentWork(val isRunning: Flow<Boolean>)
