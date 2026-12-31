package app.malgyeol.core.modelmanager.source

import app.malgyeol.core.modelmanager.catalog.ModelCatalog
import app.malgyeol.core.modelmanager.catalog.Recipe
import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 결과 파일의 한 토막. 적힌 바이트를 그대로 쓰거나([bytes]) 공식 파일의 [from] 부터 [count] 바이트를 옮긴다.
 *
 * @property swap `[바깥, 행, 열]`. 있으면 16비트 값의 행과 열을 바꿔 적는다
 */
@Serializable
internal data class RecipeStep(
    val bytes: String? = null,
    @SerialName("from") val from: Long = 0,
    val count: Int = 0,
    val swap: List<Int>? = null,
)

/**
 * 공식 파일을 읽으면서 엔진이 읽는 파일의 바이트를 내준다.
 *
 * 값을 계산하지 않고 자리만 옮긴다. 결과는 PC 에서 변환하고 정확도를 잰 파일과 바이트까지 같아야 하며,
 * 그 확인은 설치하는 쪽이 블록 해시로 한다. 중간 파일이 없어 저장공간을 두 배로 쓰지 않는다.
 */
internal class RebuiltByteSource(private val origin: ByteSource, steps: List<RecipeStep>) : ByteSource {
    /** 결과의 [start] 부터 놓이는 토막. */
    private sealed interface Piece {
        val start: Long
        val length: Int

        class Literal(override val start: Long, val bytes: ByteArray) : Piece {
            override val length get() = bytes.size
        }

        /** 공식 파일의 [from] 에서 온다. [shape] 가 있으면 `(행, 열)` 을 바꾼다. */
        class Moved(override val start: Long, override val length: Int, val from: Long, val shape: Pair<Int, Int>?) : Piece
    }

    /** 공식 파일에서 한 번에 읽을 구간. [range] 안에 [piece] 의 바이트가 있다. */
    private class Need(val piece: Piece.Moved, val range: LongRange)

    private val pieces: List<Piece> = buildList {
        var at = 0L
        for (step in steps) {
            val piece = step.bytes?.let { Piece.Literal(at, Base64.getDecoder().decode(it)) }
                ?: Piece.Moved(at, step.count, step.from, step.swap?.let { (_, rows, columns) -> rows to columns })
            add(piece)
            at += piece.length
        }
    }

    override val size: Long = pieces.last().run { start + length }
    override val isRemote get() = origin.isRemote

    override fun read(offset: Long, into: ByteArray, at: Int, count: Int, onBytes: (Int) -> Unit) {
        val end = offset + count
        // 사이의 틈과 뒤집을 텐서의 나머지까지 읽으므로, 실제로 읽은 양이 아니라 채울 양을 넘지 않게 알린다.
        var reported = 0
        val report = { bytes: Int ->
            val step = minOf(bytes, count - reported)
            reported += step
            if (step > 0) onBytes(step)
        }

        /** [bytes] 는 [piece] 의 [skipped] 바이트부터다. */
        fun place(piece: Piece, bytes: ByteArray, bytesAt: Int, skipped: Int) {
            val from = maxOf(offset, piece.start + skipped)
            val length = (minOf(end, piece.start + piece.length) - from).toInt()
            System.arraycopy(bytes, bytesAt + (from - piece.start - skipped).toInt(), into, at + (from - offset).toInt(), length)
        }

        val needed = pieces.filter { it.start < end && it.start + it.length > offset }
        needed.filterIsInstance<Piece.Literal>().forEach { place(it, it.bytes, bytesAt = 0, skipped = 0) }
        for (run in runs(needed.filterIsInstance<Piece.Moved>().map { it.need(offset, end) })) {
            val start = run.first().range.first
            val bytes = ByteArray((run.maxOf { it.range.last } + 1 - start).toInt())
            origin.read(start, bytes, 0, bytes.size, report)
            for ((piece, range) in run.map { it.piece to it.range }) {
                val bytesAt = (range.first - start).toInt()
                if (piece.shape == null) {
                    place(piece, bytes, bytesAt, skipped = (range.first - piece.from).toInt())
                } else {
                    val source = bytes.copyOfRange(bytesAt, bytesAt + piece.length)
                    place(piece, swapped(source, piece.shape.first, piece.shape.second), bytesAt = 0, skipped = 0)
                }
            }
        }
        report(count)
    }

    /** 뒤집을 텐서는 어느 바이트가 어디로 가는지 얽혀 있어 통째로 읽는다. */
    private fun Piece.Moved.need(offset: Long, end: Long): Need {
        if (shape != null) return Need(this, from until from + length)
        val first = maxOf(offset, start) - start
        val last = minOf(end, start + length) - start
        return Need(this, from + first until from + last)
    }

    /** 공식 파일에서 가까이 있는 것끼리 묶는다. 작은 텐서마다 따로 청하면 요청이 수백 번으로 는다. */
    private fun runs(needs: List<Need>): List<List<Need>> = buildList<MutableList<Need>> {
        for (need in needs.sortedBy { it.range.first }) {
            val last = lastOrNull()?.last()
            if (last != null && need.range.first - last.range.last <= GAP_LIMIT) last().add(need) else add(mutableListOf(need))
        }
    }

    override fun close() = origin.close()

    companion object {
        private const val GAP_LIMIT = 64 * 1024

        fun of(origin: ByteSource, recipe: Recipe) =
            RebuiltByteSource(origin, Json.decodeFromString(ModelCatalog.readBundled(recipe.steps)))

        /** `[행][열]` 로 놓인 16비트 값을 `[열][행]` 으로. 앞에 묶음 차원이 있으면 묶음마다 한다. */
        fun swapped(source: ByteArray, rows: Int, columns: Int): ByteArray {
            val result = ByteArray(source.size)
            val group = rows * columns * 2
            var out = 0
            for (start in source.indices step group) {
                for (column in 0 until columns) {
                    for (row in 0 until rows) {
                        val from = start + (row * columns + column) * 2
                        result[out++] = source[from]
                        result[out++] = source[from + 1]
                    }
                }
            }
            return result
        }
    }
}
