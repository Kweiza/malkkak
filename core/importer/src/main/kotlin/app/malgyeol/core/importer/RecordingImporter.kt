package app.malgyeol.core.importer

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.malgyeol.core.audio.capture.StorageProbe
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.importer.decode.AudioDecoder
import app.malgyeol.core.importer.decode.DecodeEnd
import app.malgyeol.core.importer.decode.DecodedWav
import app.malgyeol.core.importer.decode.MonoWavSink
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 가져올 파일 하나. */
internal data class ImportRequest(val id: String, val uri: Uri, val info: SourceInfo, val folderId: Long?)

/**
 * 파일 하나를 녹음 하나로 만든다.
 *
 * 다 될 때까지는 [ImportStaging] 에만 쓴다. 끝나면 DB 행을 먼저 넣고 폴더를 옮기고 행을 마무리한다. 그 사이에
 * 앱이 죽으면 남은 행을 녹음 복구가 본다. 폴더를 옮겼으면 제목까지 되살아나고, 옮기기 전이면 행이 지워진다.
 */
internal class RecordingImporter @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val sources: SourceFiles,
    private val decoder: AudioDecoder,
    private val staging: ImportStaging,
    private val files: RecordingFiles,
    private val repository: RecordingRepository,
    private val storage: StorageProbe,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /**
     * @throws ImportException 가져올 수 없을 때.
     * @throws IOException 이 기기에 쓰지 못했을 때.
     */
    suspend fun import(request: ImportRequest, onProgress: (ImportStatus.Working) -> Unit): ImportStatus.Done =
        withContext(io) {
            val checkActive = { ensureActive() }
            val space = SpaceGuard(storage)
            val audio = files.audio(request.id).let { File(staging.directory(request.id), it.name) }
            val original = originalIn(staging.directory(request.id), request.info.extension)
            sources.open(request.uri).seekable(original, space, checkActive).use { source ->
                val (wav, end) = decode(source.fileDescriptor, audio, space, checkActive, onProgress)
                keepOriginal(source, original, audio.length(), space, checkActive)
                val createdAt = recordedAt(source.fileDescriptor, request.info, System.currentTimeMillis())
                withContext(NonCancellable) { register(request, wav, createdAt, audio.length() + original.length()) }
                ImportStatus.Done(wav.durationMillis, shortfallOf(wav, end))
            }
        }

    /** 자리를 옮겨 가며 읽을 수 없는 파일은 [copy] 에 먼저 받아 그것을 읽는다. */
    private fun ParcelFileDescriptor.seekable(copy: File, space: SpaceGuard, checkActive: () -> Unit): ParcelFileDescriptor {
        if (canSeek()) return this
        use { copyBytes(it, copy, space, checkActive) }
        return ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun decode(
        source: FileDescriptor,
        target: File,
        space: SpaceGuard,
        checkActive: () -> Unit,
        onProgress: (ImportStatus.Working) -> Unit,
    ): Pair<DecodedWav, DecodeEnd> {
        var reportedAt = 0L
        val report = { decoded: Long, declared: Long? ->
            val now = System.nanoTime()
            if (now - reportedAt >= REPORT_EVERY_NANOS) {
                reportedAt = now
                onProgress(ImportStatus.Working(decoded, declared?.takeIf { it >= decoded }?.let { decoded.toFloat() / it }))
            }
        }
        MonoWavSink(target, space, report).use { sink ->
            val end = decoder.decode(source, sink, checkActive)
            val wav = sink.finish()
                ?: throw ImportException(if (end == DecodeEnd.BROKEN) ImportProblem.UNREADABLE else ImportProblem.NO_AUDIO)
            return wav to end
        }
    }

    /** [original] 은 이미 받아 둔 것일 수 있다. 원본을 못 두는 것은 가져오기의 실패가 아니다. */
    private fun keepOriginal(
        source: ParcelFileDescriptor,
        original: File,
        wavBytes: Long,
        space: SpaceGuard,
        checkActive: () -> Unit,
    ) {
        val size = source.statSize
        val isKept = isWorthKeeping(size, wavBytes) && (original.exists() || space.hasRoomFor(size)) && try {
            if (!original.exists()) copyBytes(source, original, space, checkActive)
            original.length() == size
        } catch (_: IOException) {
            false
        }
        if (!isKept) original.delete()
    }

    private fun copyBytes(source: ParcelFileDescriptor, target: File, space: SpaceGuard, checkActive: () -> Unit) {
        // 이 스트림은 닫지 않는다. 파일의 주인은 source 다.
        val input = FileInputStream(source.fileDescriptor)
        if (source.canSeek()) input.channel.position(0)
        val buffer = ByteArray(COPY_BYTES)
        FileOutputStream(target).use { output ->
            while (true) {
                checkActive()
                val count = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    throw ImportException(ImportProblem.UNREADABLE, e)
                }
                if (count < 0) break
                space.spend(count)
                output.write(buffer, 0, count)
            }
            output.fd.sync()
        }
    }

    private suspend fun register(request: ImportRequest, wav: DecodedWav, createdAt: Long, sizeBytes: Long) {
        val (id, _, info) = request
        repository.begin(
            NewRecording(
                id = id,
                title = titleOf(info.name).ifEmpty { context.getString(R.string.import_untitled) },
                createdAt = createdAt,
                folderId = request.folderId,
                sampleRateHz = wav.format.sampleRateHz,
                channels = wav.format.channels,
            ),
        )
        try {
            staging.moveTo(id, files.directory(id))
        } catch (e: IOException) {
            repository.delete(id)
            throw e
        }
        val inputName = info.extension?.let { context.getString(R.string.import_input_name, it.uppercase()) }
            ?: context.getString(R.string.import_input_name_unknown)
        val source = wav.source
        repository.setInput(
            id, inputName,
            "import=${info.extension} rate=${source.sampleRateHz} channels=${source.channels} encoding=${source.encoding}",
        )
        repository.finish(id, wav.durationMillis, sizeBytes)
    }

    private companion object {
        const val COPY_BYTES = 256 * 1024
        const val REPORT_EVERY_NANOS = 200_000_000L
    }
}

internal fun titleOf(fileName: String): String =
    fileName.dropLast(extensionOf(fileName)?.let { it.length + 1 } ?: 0).trim()

/** 녹음한 때. 파일 안에 적힌 것, 건넨 앱이 알려 준 고친 때, 지금 순서로 믿는다. */
private fun recordedAt(source: FileDescriptor, info: SourceInfo, now: Long): Long {
    val written = MediaMetadataRetriever().use {
        try {
            it.setDataSource(source)
            it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
        } catch (_: RuntimeException) {
            null
        }
    }
    return mediaDate(written, now) ?: info.modifiedAt?.takeIf { isPlausible(it, now) } ?: now
}

/** 다 가져오지 못했을 수 있으면 그 까닭. */
internal fun shortfallOf(wav: DecodedWav, end: DecodeEnd): Shortfall? {
    if (end == DecodeEnd.BROKEN) return Shortfall.Broken
    val declared = wav.declared?.takeIf { !it.isEstimated } ?: return null
    // 압축 형식은 끝을 조각 단위로 맞추므로 조금은 어긋난다.
    val tolerance = maxOf(2_000, declared.millis / 100)
    return Shortfall.Shorter(declared.millis).takeIf { declared.millis - wav.durationMillis > tolerance }
}
