package app.malgyeol.core.audio.waveform

import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import java.io.File
import java.io.IOException
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** 재생 화면용 파형. 처음 열 때 만들고 녹음 옆에 둔다. 지워져도 원본에서 다시 만든다. */
class WaveformStore @Inject constructor(
    private val files: RecordingFiles,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    @Throws(IOException::class)
    suspend fun load(recordingId: String): FloatArray = withContext(io) {
        val cache = files.waveform(recordingId)
        readCache(cache) ?: WaveformExtractor
            .extract(files.audio(recordingId), BINS) { isActive }
            .also { writeCache(cache, it) }
    }

    private fun readCache(cache: File): FloatArray? {
        if (!cache.exists()) return null
        val bytes = cache.readBytes()
        return FloatArray(bytes.size) { (bytes[it].toInt() and 0xFF) / MAX_BYTE }
    }

    private fun writeCache(cache: File, heights: FloatArray) {
        val partial = File(cache.path + ".tmp")
        partial.writeBytes(ByteArray(heights.size) { (heights[it] * MAX_BYTE).roundToInt().toByte() })
        if (!partial.renameTo(cache)) partial.delete()
    }

    private companion object {
        const val BINS = 800
        const val MAX_BYTE = 255f
    }
}
