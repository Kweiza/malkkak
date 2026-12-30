package app.malgyeol.core.inference

import kotlinx.coroutines.flow.Flow

/**
 * 이 휴대폰의 NPU 가 시험 입력에 맞는 답을 냈는지.
 *
 * @property detail 공식 출력과 견준 값. 답을 보지도 못했으면 그 까닭이다.
 */
data class NpuCheck(val isRight: Boolean, val detail: String)

/**
 * NPU 는 틀린 답도 오류 없이 낸다. 칩마다 재 볼 수 없으므로 모델을 처음 쓸 때 엔진이 확인하고 여기에 적어 둔다.
 *
 * 모델 파일, 앱, 시스템 가운데 하나라도 바뀌면 적어 둔 것은 없는 것이 되고 다음에 쓸 때 다시 확인한다.
 */
interface NpuChecks {
    /** 마지막으로 확인한 것. 화면이 본다. */
    val latest: Flow<NpuCheck?>

    /** [model] 을 확인한 것. 아직 하지 않았으면 null. */
    fun observe(model: VerifiedModel): Flow<NpuCheck?>
}
