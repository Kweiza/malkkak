package app.malgyeol.core.modelmanager

import app.malgyeol.core.common.UrgentWork
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelSpec

/**
 * 설치가 멈춘 까닭. 사람이 무언가 해야 다시 나아갈 수 있는 것만 있다. 연결이 끊긴 것은 스스로 다시 잇는다.
 *
 * @property amount [Kind.NO_SPACE] 는 모자란 바이트, [Kind.SERVER_REFUSED] 는 응답 번호, [Kind.FILE_DAMAGED] 와
 *   [Kind.DAMAGED] 는 틀린 블록 수
 */
data class InstallProblem(val kind: Kind, val amount: Long = 0) {
    enum class Kind {
        NO_SPACE,
        SERVER_REFUSED,
        /** 서버의 파일이 고정한 파일과 다르다. */
        SERVER_MISMATCH,
        /** 고른 파일이 이 모델이 아니다. */
        WRONG_FILE,
        /** 고른 파일의 일부가 깨졌다. 맞는 블록은 받아 두었다. */
        FILE_DAMAGED,
        FILE_UNREADABLE,
        /** 설치된 파일이 깨진 것을 찾았다. */
        DAMAGED,
        /** 저장소에 쓰거나 다시 읽지 못했다. */
        STORAGE_FAILED,
    }

    internal fun encoded(): String = "$kind $amount"

    internal companion object {
        fun parse(text: String?): InstallProblem? {
            val (kind, amount) = text?.trim()?.split(' ')?.takeIf { it.size == 2 } ?: return null
            return InstallProblem(Kind.entries.firstOrNull { it.name == kind } ?: return null, amount.toLongOrNull() ?: 0)
        }
    }
}

/** 설치하면서 지금 하는 일. */
sealed interface InstallActivity {
    val doneBytes: Long
    val totalBytes: Long

    /** 때가 되면 저절로 이어진다. */
    data class Waiting(
        override val doneBytes: Long,
        override val totalBytes: Long,
        val why: Why = Why.START,
    ) : InstallActivity {
        enum class Why {
            /** 시스템이 시작해 주기를 기다린다. 맞는 연결이 없으면 연결될 때까지다. */
            START,
            /** 다른 모델을 받는 중이라 그다음 차례를 기다린다. */
            TURN,
            /** 받다가 끊겨 잠시 쉬는 중이다. */
            RETRY,
            /** 더 급한 일([UrgentWork])에 비켜 주고 있다. */
            YIELDING,
        }
    }

    /** @property bytesPerSecond 아직 모르면 0 */
    data class Receiving(
        override val doneBytes: Long,
        override val totalBytes: Long,
        val bytesPerSecond: Long,
    ) : InstallActivity

    /** @property isYielding 더 급한 일([UrgentWork])에 비켜 주고 있다. 그 일이 끝나면 처음부터 다시 읽는다 */
    data class Verifying(
        override val doneBytes: Long,
        override val totalBytes: Long,
        val isYielding: Boolean = false,
    ) : InstallActivity

    /** @property problem 사용자가 멈췄으면 null */
    data class Stopped(
        override val doneBytes: Long,
        override val totalBytes: Long,
        val problem: InstallProblem?,
    ) : InstallActivity
}

/**
 * 모델 하나의 지금.
 *
 * @property installed 지금 쓸 수 있는 파일. 새 판을 받는 동안에는 전에 설치한 판이 남아 있다
 * @property activity 하는 일이 없으면 null
 * @property request 시스템에 맡겨 둔 부탁. 기다리거나 돌고 있을 때만 있다
 */
data class ModelStatus(
    val spec: ModelSpec,
    val installed: InstalledModel?,
    val activity: InstallActivity?,
    val request: InstallRequest? = null,
) {
    val hasUpdate: Boolean get() = installed != null && installed.sha256 != spec.file.sha256

    /** 앱에 있어야 하는 모델인데 지금 쓸 수 있는 파일이 없다. */
    val isMissing: Boolean get() = spec.id.isUsable && !spec.id.isOptional && installed == null

    /** 손대지 않아도 끝까지 간다. */
    val isInProgress: Boolean get() = activity != null && activity !is InstallActivity.Stopped

    /** 앞으로 더 받아야 하는 크기. 맞는 것으로 확인한 블록은 다시 받지 않는다. */
    val remainingBytes: Long
        get() = when (activity) {
            null -> if (installed == null || hasUpdate) spec.file.size else 0
            is InstallActivity.Verifying -> 0
            is InstallActivity.Waiting, is InstallActivity.Receiving, is InstallActivity.Stopped -> spec.file.size - activity.doneBytes
        }
}

/** 설치를 부탁하는 말. 앱이 죽어도 남도록 시스템의 작업에 담긴다. */
sealed interface InstallRequest {
    val id: ModelId

    data class Download(override val id: ModelId, val wifiOnly: Boolean) : InstallRequest

    data class LocalFile(override val id: ModelId, val uri: String) : InstallRequest
}

/** 설치 작업을 앱보다 오래 사는 곳에 맡긴다. 모델마다 작업은 하나이고, 새로 맡기면 앞의 것을 대신한다. */
interface InstallJobs {
    /** 시스템이 받아 주지 않으면 false. */
    fun start(request: InstallRequest): Boolean

    fun cancel(id: ModelId)

    /** 기다리거나 돌고 있는 부탁. */
    fun scheduled(id: ModelId): InstallRequest?
}
