package app.malgyeol.core.modelmanager

import app.malgyeol.core.modelmanager.catalog.ModelId
import kotlinx.coroutines.flow.StateFlow

/** 화면이 모델을 내려받는 데 쓰는 것. */
interface ModelDownloads {
    /** 디스크를 다 읽기 전에는 null. */
    val statuses: StateFlow<List<ModelStatus>?>

    /** 받고 있는 것을 다른 네트워크 조건으로 다시 부르면 받은 데서 이어 간다. */
    fun download(id: ModelId, wifiOnly: Boolean)

    fun pause(id: ModelId)

    suspend fun availableSpace(): Long

    /** [ids] 를 모두 설치하려면 더 비워야 하는 크기. 이미 설치했거나 자리를 잡아 둔 만큼은 세지 않는다. 넉넉하면 0. */
    suspend fun shortageFor(ids: Collection<ModelId>): Long
}
