package app.malgyeol.core.modelmanager.files

import app.malgyeol.core.modelmanager.catalog.PinnedFile
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.BitSet
import java.util.HexFormat

/** 파일을 처음부터 끝까지 읽어 본 결과. */
internal class FileCheck(val sha256: String, val goodBlocks: BitSet)

/**
 * 받는 중인 파일과, 어느 블록이 맞는지 적은 기록.
 *
 * 블록을 쓴 다음에 기록하므로 앱이 죽으면 마지막 블록 하나만 다시 받는다. 전원이 끊겨 기록만 남고
 * 내용이 사라진 블록은 설치를 마치기 전의 전체 확인([check])에서 드러난다.
 */
internal class PartialFile(private val file: File, private val journalFile: File, private val pinned: PinnedFile) : Closeable {
    private val content: RandomAccessFile
    private val journal: RandomAccessFile
    private val good: BitSet

    init {
        checkNotNull(file.parentFile).mkdirs()
        val isNew = !file.exists()
        val isJournalLost = !isNew && journalFile.length() != pinned.blockCount.toLong()
        content = RandomAccessFile(file, "rw")
        journal = RandomAccessFile(journalFile, "rw")
        good = when {
            isNew -> BitSet()
            // 기록을 잃었으면 내용을 다시 읽어 되살린다. 받은 것을 버리지 않는다.
            isJournalLost -> check(file, pinned).goodBlocks
            else -> readJournal(journalFile, pinned)
        }
        if (isNew || isJournalLost) rewriteJournal()
    }

    val length: Long get() = content.length()

    val goodBytes: Long get() = bytesIn(good, pinned)

    fun missingBlocks(): List<Int> = (0 until pinned.blockCount).filterNot(good::get)

    /** 자리를 미리 잡는다. 받다가 저장공간이 모자라는 일이 없게 한다. */
    fun reserve(allocate: (RandomAccessFile, Long) -> Unit) = allocate(content, pinned.size)

    fun write(block: Int, bytes: ByteArray) {
        content.seek(pinned.blockStart(block))
        content.write(bytes, 0, pinned.blockLength(block))
        good.set(block)
        journal.seek(block.toLong())
        journal.write(1)
    }

    /** 전체 확인에서 틀린 블록을 다시 받을 것으로 돌려놓는다. */
    fun keepOnly(blocks: BitSet) {
        good.clear()
        good.or(blocks)
        rewriteJournal()
    }

    fun check(onBytes: (Int) -> Unit): FileCheck {
        content.fd.sync()
        return check(file, pinned, onBytes)
    }

    private fun rewriteJournal() {
        journal.setLength(0)
        journal.write(encode(good, pinned))
    }

    override fun close() {
        journal.close()
        content.close()
    }

    companion object {
        fun readJournal(journal: File, pinned: PinnedFile): BitSet = BitSet().apply {
            if (journal.length() != pinned.blockCount.toLong()) return@apply
            journal.readBytes().forEachIndexed { block, mark -> set(block, mark.toInt() == 1) }
        }

        /** 도중에 끊겨 짧게 적힌 기록은 길이가 달라 [readJournal] 이 쓰지 않는다. */
        fun writeJournal(journal: File, pinned: PinnedFile, good: BitSet) = journal.writeBytes(encode(good, pinned))

        private fun encode(good: BitSet, pinned: PinnedFile) = ByteArray(pinned.blockCount) { if (good[it]) 1 else 0 }

        fun bytesIn(blocks: BitSet, pinned: PinnedFile): Long =
            (0 until pinned.blockCount).filter(blocks::get).sumOf { pinned.blockLength(it).toLong() }

        /** 한 번 읽으면서 블록 해시와 전체 해시를 함께 낸다. */
        fun check(file: File, pinned: PinnedFile, onBytes: (Int) -> Unit = {}): FileCheck {
            val whole = MessageDigest.getInstance("SHA-256")
            val good = BitSet()
            val buffer = ByteArray(pinned.blockSize)
            file.inputStream().use { input ->
                for (block in 0 until pinned.blockCount) {
                    val length = pinned.blockLength(block)
                    val read = input.readNBytes(buffer, 0, length)
                    whole.update(buffer, 0, read)
                    good.set(block, read == length && sha256(buffer, length) == pinned.blockHash(block))
                    onBytes(read)
                }
            }
            return FileCheck(HexFormat.of().formatHex(whole.digest()), good)
        }

        fun sha256(bytes: ByteArray, count: Int): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").apply { update(bytes, 0, count) }.digest())
    }
}
