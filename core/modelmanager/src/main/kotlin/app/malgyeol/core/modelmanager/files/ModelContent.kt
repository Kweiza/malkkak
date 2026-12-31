package app.malgyeol.core.modelmanager.files

import app.malgyeol.core.modelmanager.catalog.FilePart
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * 모델의 내용이 디스크에 놓이는 꼴. 이어 붙이면 고정한 파일 하나와 바이트까지 같다.
 *
 * @property place 파일 하나로 된 모델이면 그 파일, 여럿이면 그것들이 든 폴더. 엔진에는 이것을 준다.
 */
internal class ModelContent(val place: File, size: Long, parts: List<FilePart>) {
    private class Piece(val file: File, val start: Long, val size: Long)

    private val pieces: List<Piece> = if (parts.isEmpty()) listOf(Piece(place, 0, size)) else {
        var start = 0L
        parts.map { part -> Piece(File(place, part.name), start, part.size).also { start += part.size } }
    }

    /** 디스크를 차지한 만큼. */
    val length: Long get() = pieces.sumOf { it.file.length() }

    /** 하나라도 손대면 달라진다. */
    val lastModified: Long get() = pieces.maxOf { it.file.lastModified() }

    /** 파일마다 제 크기다. */
    val isWhole: Boolean get() = pieces.all { it.file.length() == it.size }

    fun exists(): Boolean = place.exists()

    /** [other] 자리에 있던 것은 사라진다. 옮기지 못하면 false. */
    fun moveTo(other: ModelContent): Boolean {
        // 폴더는 비어 있지 않은 폴더를 덮지 못한다.
        if (other.place.isDirectory) other.place.deleteRecursively()
        return place.renameTo(other.place)
    }

    fun setReadOnly() = pieces.forEach { it.file.setReadOnly() }

    fun setWritable() = pieces.forEach { it.file.setWritable(true, true) }

    /** 없는 파일은 새로 만들고 연다. 제 크기를 넘은 끝은 어느 블록도 아니라 다시 채워지지 않으므로 여기서 버린다. */
    fun openForWriting(): Open {
        pieces.forEach { checkNotNull(it.file.parentFile).mkdirs() }
        return open("rw").also(Open::cutExcess)
    }

    fun openForReading(): Open = open("r")

    private fun open(mode: String): Open {
        val opened = mutableListOf<RandomAccessFile>()
        try {
            pieces.forEach { opened += RandomAccessFile(it.file, mode) }
        } catch (e: IOException) {
            opened.forEach(RandomAccessFile::close)
            throw e
        }
        return Open(opened)
    }

    /** 자리는 이어 붙인 내용에서의 것이다. */
    inner class Open(private val files: List<RandomAccessFile>) : Closeable {
        fun write(position: Long, bytes: ByteArray, count: Int) = each(position, count) { file, at, offset, length ->
            file.seek(at)
            file.write(bytes, offset, length)
        }

        /** [buffer] 를 앞에서부터 채운다. 파일이 짧아 채우지 못했으면 false. */
        fun read(position: Long, buffer: ByteArray, count: Int): Boolean {
            var isFull = true
            each(position, count) { file, at, offset, length ->
                if (file.length() < at + length) {
                    isFull = false
                } else {
                    file.seek(at)
                    file.readFully(buffer, offset, length)
                }
            }
            return isFull
        }

        fun cutExcess() = files.forEachIndexed { i, file -> if (file.length() > pieces[i].size) file.setLength(pieces[i].size) }

        /** 저장장치에 다 쓰일 때까지 기다린다. */
        fun sync() = files.forEach { it.fd.sync() }

        /** 파일마다 제 크기만큼 자리를 잡는다. */
        fun reserve(allocate: (RandomAccessFile, Long) -> Unit) =
            files.forEachIndexed { i, file -> if (file.length() < pieces[i].size) allocate(file, pieces[i].size) }

        override fun close() = files.forEach(RandomAccessFile::close)

        private inline fun each(position: Long, count: Int, action: (RandomAccessFile, at: Long, offset: Int, length: Int) -> Unit) {
            pieces.forEachIndexed { i, piece ->
                val from = maxOf(position, piece.start)
                val until = minOf(position + count, piece.start + piece.size)
                if (from < until) action(files[i], from - piece.start, (from - position).toInt(), (until - from).toInt())
            }
        }
    }
}
