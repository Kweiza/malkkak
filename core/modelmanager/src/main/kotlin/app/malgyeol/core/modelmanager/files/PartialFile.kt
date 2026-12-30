package app.malgyeol.core.modelmanager.files

import app.malgyeol.core.modelmanager.catalog.PinnedFile
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.BitSet
import java.util.HexFormat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 파일을 처음부터 끝까지 읽어 본 결과. */
internal class FileCheck(sha256: String, val goodBlocks: BitSet, private val pinned: PinnedFile) {
    val isWhole: Boolean = sha256 == pinned.sha256

    val wrongBlocks: Int get() = pinned.blockCount - goodBlocks.cardinality()
}

/**
 * 받는 중인 파일과, 어느 블록이 맞는지 적은 기록.
 *
 * 블록을 쓴 다음에 기록하므로 앱이 죽으면 마지막 블록 하나만 다시 받는다. 전원이 끊겨 기록만 남고
 * 내용이 사라진 블록은 설치를 마치기 전의 전체 확인([check])에서 드러난다. 기록을 잃었으면 [check] 로 되살리기 전까지
 * 맞는 블록이 하나도 없는 것으로 친다.
 */
internal class PartialFile(private val content: ModelContent, private val journalFile: File, private val pinned: PinnedFile) : Closeable {
    private val opened: ModelContent.Open
    private val journal: RandomAccessFile
    private val good: BitSet

    init {
        val isNew = !content.exists()
        opened = content.openForWriting()
        good = if (isNew) BitSet() else readJournal(journalFile, pinned)
        journal = RandomAccessFile(journalFile, "rw")
        // 잃은 기록을 빈 것으로 적지 않는다. 되살리기 전에 앱이 죽으면 받은 것을 모두 버리게 된다.
        if (isNew) rewriteJournal()
    }

    val length: Long get() = content.length

    val goodBytes: Long get() = bytesIn(good, pinned)

    fun missingBlocks(): List<Int> = (0 until pinned.blockCount).filterNot(good::get)

    /** 자리를 미리 잡는다. 받다가 저장공간이 모자라는 일이 없게 한다. */
    fun reserve(allocate: (RandomAccessFile, Long) -> Unit) = opened.reserve(allocate)

    fun write(block: Int, bytes: ByteArray) {
        opened.write(pinned.blockStart(block), bytes, pinned.blockLength(block))
        good.set(block)
        journal.seek(block.toLong())
        journal.write(1)
    }

    /** 전체 확인에서 알아낸 대로 기록을 고친다. 나머지는 다시 받는다. */
    fun keepOnly(blocks: BitSet) {
        good.clear()
        good.or(blocks)
        rewriteJournal()
    }

    suspend fun check(onBytes: (Int) -> Unit): FileCheck {
        opened.sync()
        return check(content, pinned, onBytes)
    }

    private fun rewriteJournal() {
        journal.setLength(0)
        journal.write(encode(good, pinned))
    }

    override fun close() {
        journal.close()
        opened.close()
    }

    companion object {
        /** 도중에 끊겨 짧게 적힌 기록도 잃은 것으로 본다. */
        fun hasJournal(journal: File, pinned: PinnedFile): Boolean = journal.length() == pinned.blockCount.toLong()

        fun readJournal(journal: File, pinned: PinnedFile): BitSet = BitSet().apply {
            if (!hasJournal(journal, pinned)) return@apply
            journal.readBytes().forEachIndexed { block, mark -> set(block, mark.toInt() == 1) }
        }

        fun writeJournal(journal: File, pinned: PinnedFile, good: BitSet) = journal.writeBytes(encode(good, pinned))

        private fun encode(good: BitSet, pinned: PinnedFile) = ByteArray(pinned.blockCount) { if (good[it]) 1 else 0 }

        fun bytesIn(blocks: BitSet, pinned: PinnedFile): Long =
            (0 until pinned.blockCount).filter(blocks::get).sumOf { pinned.blockLength(it).toLong() }

        /** 한 번 읽으면서 블록 해시와 전체 해시를 함께 낸다. 부른 스레드에서 읽고, 취소되면 읽던 블록까지만 읽는다. */
        suspend fun check(content: ModelContent, pinned: PinnedFile, onBytes: (Int) -> Unit): FileCheck {
            val context = currentCoroutineContext()
            val whole = MessageDigest.getInstance("SHA-256")
            val good = BitSet()
            val buffer = ByteArray(pinned.blockSize)
            content.openForReading().use { opened ->
                for (block in 0 until pinned.blockCount) {
                    context.ensureActive()
                    val length = pinned.blockLength(block)
                    val isFull = opened.read(pinned.blockStart(block), buffer, length)
                    if (isFull) whole.update(buffer, 0, length)
                    good.set(block, isFull && sha256(buffer, length) == pinned.blockHash(block))
                    onBytes(length)
                }
            }
            return FileCheck(HexFormat.of().formatHex(whole.digest()), good, pinned)
        }

        fun sha256(bytes: ByteArray, count: Int): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").apply { update(bytes, 0, count) }.digest())
    }
}
