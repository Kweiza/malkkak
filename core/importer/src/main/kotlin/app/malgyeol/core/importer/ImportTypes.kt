package app.malgyeol.core.importer

import app.malgyeol.core.common.UrgentWork
import java.io.IOException

/** 가져오지 못한 까닭. */
enum class ImportProblem {
    /** 파일을 열 수 없거나, 소리나 영상 파일이 아니거나, 깨졌다. */
    UNREADABLE,

    /** 영상에 소리가 없다. */
    NO_AUDIO,

    /** 소리는 있지만 이 기기에 풀 수 있는 해독기가 없다. */
    UNSUPPORTED,
    NO_SPACE,

    /** 시스템이 하루에 허락한 시간을 다 썼다. */
    TIME_LIMIT,

    /** 앱 안의 문제로 저장하지 못했다. */
    NOT_SAVED,
}

internal class ImportException(val problem: ImportProblem, cause: Throwable? = null) :
    IOException(problem.name, cause)

/** 가져오기를 부탁받은 파일 하나. */
data class ImportItem(val id: String, val name: String, val status: ImportStatus) {
    val isSettled: Boolean get() = status is ImportStatus.Done || status is ImportStatus.Failed
}

sealed interface ImportStatus {
    data object Waiting : ImportStatus

    /** @property fraction 파일에 적힌 길이를 믿을 수 없으면 null. */
    data class Working(val decodedMillis: Long, val fraction: Float?) : ImportStatus

    /** 더 급한 일([UrgentWork])에 비켜 주고 있다. 그 일이 끝나면 멈춘 자리부터 저절로 잇는다. */
    data object Resting : ImportStatus

    /** 가져와서 목록에 있다. 녹음의 id 는 [ImportItem.id] 와 같다. */
    data class Done(val durationMillis: Long, val shortfall: Shortfall? = null) : ImportStatus

    data class Failed(val problem: ImportProblem) : ImportStatus
}

/** 파일의 끝까지 가져왔다고 말할 수 없는 까닭. */
sealed interface Shortfall {
    /** 도중부터 깨져 있어 그 앞까지만 가져왔다. */
    data object Broken : Shortfall

    /** 적힌 길이보다 짧다. 잘린 파일일 수도, 적힌 길이가 틀렸을 수도 있어 있는 그대로만 말한다. */
    data class Shorter(val declaredMillis: Long) : Shortfall
}
