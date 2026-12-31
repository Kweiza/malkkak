package app.malgyeol.core.modelmanager.files

import app.malgyeol.core.common.usedBytes
import app.malgyeol.core.modelmanager.InstallProblem
import app.malgyeol.core.modelmanager.InstalledModel
import app.malgyeol.core.modelmanager.catalog.FilePart
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelSpec
import java.io.File
import java.io.IOException
import java.util.BitSet
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 전체 해시까지 확인한 뒤에만 쓰는 증서. 이것이 있고 파일이 그때 그대로여야 설치된 것이다. */
@Serializable
private data class Receipt(
    val id: ModelId,
    val revision: String,
    val precision: String,
    val name: String,
    val size: Long,
    val sha256: String,
    val lastModified: Long,
    val installedAt: Long,
    /** 여러 파일로 나눠 둔 모델에만 있다. */
    val parts: List<FilePart> = emptyList(),
)

/** 다 받지 못한 모델. */
internal data class PartialModel(val goodBytes: Long, val problem: InstallProblem?)

/**
 * 모델 파일의 자리.
 *
 * ```
 * models/<모델>/<파일 해시 앞 12글자>/<파일>            확인이 끝난 모델. 여러 파일로 된 모델이면 폴더다
 *                                  /receipt.json    증서
 *                                  /doubt           다시 확인해야 한다는 표시
 *                                  /<파일>.part, .blocks, problem   받는 중
 * ```
 *
 * 판마다 폴더가 달라, 새 판을 다 받아 확인할 때까지 옛 판을 그대로 쓸 수 있다.
 */
internal class ModelStore(private val root: File, private val now: () -> Long = System::currentTimeMillis) {
    private fun home(id: ModelId) = File(root, id.key)

    private fun folder(spec: ModelSpec) = File(home(spec.id), spec.file.sha256.take(12))

    private fun content(spec: ModelSpec, name: String) = ModelContent(File(folder(spec), name), spec.file.size, spec.parts)

    private fun whole(spec: ModelSpec) = content(spec, spec.file.name)

    private fun part(spec: ModelSpec) = content(spec, "${spec.file.name}.part")

    private fun journal(spec: ModelSpec) = File(folder(spec), "${spec.file.name}.blocks")

    private fun problem(spec: ModelSpec) = File(folder(spec), "problem")

    private fun doubt(spec: ModelSpec) = File(folder(spec), "doubt")

    /** 지금 쓸 수 있는 것. 목록의 판을 먼저 찾고, 없으면 전에 설치한 판을 돌려준다. */
    fun installed(spec: ModelSpec): InstalledModel? {
        val current = folder(spec)
        val others = home(spec.id).listFiles(File::isDirectory).orEmpty().filter { it != current }
        return (listOf(current) + others).firstNotNullOfOrNull(::readReceipt)
    }

    private fun readReceipt(folder: File): InstalledModel? {
        val file = File(folder, RECEIPT)
        if (!file.isFile) return null
        // 증서를 읽을 수 없으면 확인하지 않은 모델이다. 파일은 그대로 두고 다시 확인받게 한다.
        val receipt = runCatching { Json.decodeFromString<Receipt>(file.readText()) }.getOrNull() ?: return null
        val model = ModelContent(File(folder, receipt.name), receipt.size, receipt.parts)
        if (!model.isWhole || model.lastModified != receipt.lastModified) return null
        return InstalledModel(receipt.id, receipt.revision, receipt.precision, receipt.sha256, receipt.size, model.place)
    }

    fun partial(spec: ModelSpec): PartialModel? {
        reclaim(spec)
        if (!part(spec).exists()) return null
        val good = PartialFile.readJournal(journal(spec), spec.file)
        return PartialModel(PartialFile.bytesIn(good, spec.file), InstallProblem.parse(problem(spec).takeIf(File::exists)?.readText()))
    }

    /** 블록을 다 모았다. 전체를 다시 읽어 확인하는 일만 남았다. */
    fun isCollected(spec: ModelSpec): Boolean = partial(spec)?.goodBytes == spec.file.size

    /** 더 받기 전에 읽어 봐야 한다. 다 모았거나, 어느 블록이 맞는지 적은 기록을 잃었다. */
    fun needsReading(spec: ModelSpec): Boolean =
        isCollected(spec) || part(spec).exists() && !PartialFile.hasJournal(journal(spec), spec.file)

    /** 목록의 판이 설치되어 있다. */
    fun isCurrent(spec: ModelSpec): Boolean = installed(spec)?.sha256 == spec.file.sha256

    /** 증서와 어긋난 완성 파일은 받는 중인 파일로 되돌린다. 다음 설치가 맞는 블록을 골라 이어 쓴다. */
    private fun reclaim(spec: ModelSpec) {
        if (!whole(spec).exists() || part(spec).exists() || readReceipt(folder(spec)) != null) return
        withdraw(spec, good = null)
    }

    /** 이 판의 파일이 벌써 차지한 자리. 재기만 하고 아무것도 바꾸지 않아, 설치하는 중에 불러도 된다. */
    fun takenLength(spec: ModelSpec): Long =
        maxOf(part(spec).length, whole(spec).length)

    fun openPartial(spec: ModelSpec): PartialFile {
        reclaim(spec)
        return PartialFile(part(spec), journal(spec), spec.file)
    }

    fun saveProblem(spec: ModelSpec, value: InstallProblem?) {
        val file = problem(spec)
        if (value == null) {
            file.delete()
        } else if (folder(spec).isDirectory) {
            // 저장소가 꽉 찼거나 고장 나 멈춘 때일 수 있다. 적지 못하면 앱을 다시 열었을 때 까닭만 빠진다.
            runCatching { file.writeText(value.encoded()) }
        }
    }

    /** 설치한 것을 다시 확인하기로 했는데 아직 끝까지 읽지 못했다. 앱이 죽어도 남는다. */
    fun isInDoubt(spec: ModelSpec): Boolean = doubt(spec).exists()

    fun saveDoubt(spec: ModelSpec, isInDoubt: Boolean) {
        // 적지 못해도 확인은 한다. 그 전에 앱이 죽으면 다시 하지 못할 뿐이다.
        runCatching { if (isInDoubt) doubt(spec).createNewFile() else doubt(spec).delete() }
    }

    /** 확인이 끝난 파일을 제자리에 두고 증서를 쓴다. 증서가 마지막이라 도중에 죽어도 덜 된 모델이 나가지 않는다. */
    private fun commit(spec: ModelSpec) {
        val folder = folder(spec)
        val file = whole(spec)
        if (!part(spec).moveTo(file)) throw IOException("모델 파일의 이름을 바꾸지 못했다")
        file.setReadOnly()
        val receipt = Receipt(
            spec.id, spec.revision, spec.precision, spec.file.name, spec.file.size, spec.file.sha256,
            file.lastModified, now(), spec.parts,
        )
        val draft = File(folder, "$RECEIPT.new")
        draft.writeText(Json.encodeToString(receipt))
        if (!draft.renameTo(File(folder, RECEIPT))) throw IOException("증서를 쓰지 못했다")
        journal(spec).delete()
        problem(spec).delete()
        doubt(spec).delete()
        // 새 판을 쓸 수 있게 되었으니 옛 판을 지운다. 업데이트를 누를 때 화면이 미리 알린다.
        home(spec.id).listFiles(File::isDirectory).orEmpty().filter { it != folder }.forEach(File::deleteRecursively)
        if (readReceipt(folder) == null) throw IOException("방금 쓴 증서를 읽지 못했다")
    }

    /**
     * 깨진 것이 드러난 모델을 거둔다. 맞는 블록은 남겨 틀린 블록만 다시 채운다.
     *
     * 증서를 먼저 지우므로 뒤가 실패해도 경로는 나가지 않는다. 이름을 못 바꾸면 다음에 읽을 때 [reclaim] 이 다시 한다.
     *
     * @param good 맞는 블록. 모르면 null 이고, 다음 설치가 파일을 읽어 알아낸다
     */
    private fun withdraw(spec: ModelSpec, good: BitSet?) {
        File(folder(spec), RECEIPT).delete()
        val file = whole(spec)
        file.setWritable()
        file.moveTo(part(spec))
        journal(spec).delete()
        doubt(spec).delete()
        if (good != null) runCatching { PartialFile.writeJournal(journal(spec), spec.file, good) }
    }

    /**
     * 모은 것을, 없으면 목록의 판으로 설치한 것을 처음부터 끝까지 읽는다. 온전하면 설치된 것이 되고, 아니면 맞는 블록만 남긴다.
     *
     * 취소되면 아무것도 바꾸지 않는다.
     *
     * @return 온전하지 않은 까닭. 온전하면 null
     */
    suspend fun inspect(spec: ModelSpec, onBytes: (Int) -> Unit): InstallProblem? {
        val isInstalled = !needsReading(spec)
        return try {
            val result = if (isInstalled) PartialFile.check(whole(spec), spec.file, onBytes) else {
                openPartial(spec).use { partial -> partial.check(onBytes).also { partial.keepOnly(it.goodBlocks) } }
            }
            if (result.isWhole) {
                if (isInstalled) saveDoubt(spec, false) else commit(spec)
                null
            } else {
                if (isInstalled) withdraw(spec, result.goodBlocks)
                InstallProblem(InstallProblem.Kind.DAMAGED, result.wrongBlocks.toLong())
            }
        } catch (_: IOException) {
            if (isInstalled) withdraw(spec, good = null)
            InstallProblem(InstallProblem.Kind.STORAGE_FAILED)
        }
    }

    /** 받다 만 것까지 모두 지운다. 엔진이 열어 둔 파일은 닫힐 때까지 읽을 수 있다. */
    fun remove(id: ModelId) {
        home(id).deleteRecursively()
    }

    /** 받다 만 것만 지운다. */
    fun discardPartial(spec: ModelSpec) {
        listOf(part(spec).place, journal(spec), problem(spec)).forEach(File::deleteRecursively)
    }

    /** 받다 만 것까지 모델이 차지한 자리. */
    fun usedBytes(): Long = root.usedBytes()

    private companion object {
        const val RECEIPT = "receipt.json"
    }
}
