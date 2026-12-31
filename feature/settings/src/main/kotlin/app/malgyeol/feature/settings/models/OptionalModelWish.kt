package app.malgyeol.feature.settings.models

import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.modelmanager.ModelSettings
import app.malgyeol.core.processing.ProcessingSettings
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** 없어도 되는 모델을 받을지 사람이 정해 둔 것. */
enum class OptionalWish {
    /** 아직 권하지 않았다. */
    UNASKED,
    WANTED,

    /** 권했는데 받지 않았거나, 받아도 쓰지 않을 설정을 골라 두었다. */
    DECLINED,
}

/** 없어도 되는 모델은 한 번만 권한다. 그러려면 전에 어떻게 답했는지 남겨야 한다. */
interface OptionalModelWish {
    fun observe(): Flow<OptionalWish>

    suspend fun save(isWanted: Boolean)
}

internal class SavedOptionalModelWish @Inject constructor(
    private val models: ModelSettings,
    private val processing: ProcessingSettings,
) : OptionalModelWish {
    override fun observe(): Flow<OptionalWish> = combine(models.wantsOptional, processing.transcriptionDevice) { isWanted, device ->
        when {
            // 없어도 되는 모델은 NPU 에 올릴 것 하나다. 다른 장치로 전사하기로 골랐으면 받아도 쓰지 않는다.
            device != ComputeDevice.NPU -> OptionalWish.DECLINED
            isWanted == null -> OptionalWish.UNASKED
            isWanted -> OptionalWish.WANTED
            else -> OptionalWish.DECLINED
        }
    }

    override suspend fun save(isWanted: Boolean) = models.noteWantsOptional(isWanted)
}
