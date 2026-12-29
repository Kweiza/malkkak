package app.malgyeol.core.common

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 지금 살아 있는 프로세스의 표식.
 *
 * 녹음 중인 행에 이 값을 적어 두면, 다음 실행 때 「다른 프로세스가 끝내지 못한 녹음」과
 * 「지금 막 시작한 녹음」을 시간이나 잠금 없이 가를 수 있다.
 */
@Singleton
class ProcessSession(val id: String) {
    @Inject constructor() : this(UUID.randomUUID().toString())
}
