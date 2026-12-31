package app.malgyeol.core.modelmanager

import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelTask
import java.io.File
import kotlinx.coroutines.flow.Flow

/**
 * 전체 SHA-256 까지 확인하고 설치한 모델. 이 모듈만 만들 수 있어, 확인하지 않은 파일의 경로는 밖으로 나가지 않는다.
 *
 * @property file 여러 파일로 된 모델이면 그것들이 든 폴더
 */
data class InstalledModel internal constructor(
    val id: ModelId,
    val revision: String,
    val precision: String,
    val sha256: String,
    val sizeBytes: Long,
    val file: File,
)

/** 엔진을 여는 쪽이 모델을 얻는 유일한 길. */
interface InstalledModels {
    /** 이 일에 쓸 수 있는 모델. 기본으로 정한 것이 맨 앞이고, 하나도 없으면 비어 있다. 설치와 삭제를 따라 바뀐다. */
    fun available(task: ModelTask): Flow<List<InstalledModel>>

    /**
     * 열기 직전에 부른다. 설치한 뒤로 파일이 바뀌었으면 null 이다.
     *
     * 돌려준 파일은 읽기만 한다. 연 뒤에 사용자가 모델을 지워도 닫을 때까지 읽을 수 있다.
     */
    suspend fun find(id: ModelId): InstalledModel?

    /** 엔진이 모델을 열지 못했을 때 부른다. 모든 블록을 다시 확인하고, 깨졌으면 거두어 복구를 기다린다. */
    fun verify(id: ModelId)
}
