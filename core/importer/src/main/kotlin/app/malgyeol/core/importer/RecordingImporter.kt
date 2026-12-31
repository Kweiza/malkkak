package app.malgyeol.core.importer

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.malgyeol.core.audio.capture.StorageProbe
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.UrgentWork
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.Gap
import app.malgyeol.core.database.model.GapKind
import app.malgyeol.core.database.model.IMPORT_PROFILE_PREFIX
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
    private val urgent: UrgentWork,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /**
     * 급한 일이 있으면 파일을 열어 둔 채 쉬고, 지나가면 멈춘 자리부터 잇는다. 닫고 물러나면 그사이에 건넨 앱이 파일을 지울 수 있다.
     *
     * @param onStatus [ImportStatus.Working] 과 [ImportStatus.Resting] 으로만 부른다.
     * @throws ImportException 가져올 수 없을 때.
     * @throws IOException 이 기기에 쓰지 못했을 때.
     */
    suspend fun import(request: ImportRequest, onStatus: (ImportStatus) -> Unit): ImportStatus.Done = withContext(io) {
        var working = ImportStatus.Working(0, null)
        withCheckpoint(urgent.isRunning, onRest = { onStatus(if (it) ImportStatus.Resting else working) }) { checkpoint ->
            import(request, checkpoint) {
                working = it
                onStatus(it)
            }
        }
    }

    private suspend fun import(
        request: ImportRequest,
        checkpoint: Checkpoint,
        onProgress: (ImportStatus.Working) -> Unit,
    ): ImportStatus.Done {
        val space = SpaceGuard(storage)
        val audio = staging.files.audio(request.id)
        val original = staging.files.original(request.id, request.info.extension)
        val (seekable, isWhole) = sources.open(request.uri).seekable(original, request.info.size, space, checkpoint)
        return seekable.use { source ->
            checkpoint.rest() // 해독기를 띄우기 전에 한 번 본다. 녹음하는 도중에 부탁받기도 한다.
            val (wav, end) = decode(source.fileDescriptor, audio, space, checkpoint, onProgress)
            keepOriginal(source, original, audio.length(), space, checkpoint)
            val createdAt = recordedAt(source.fileDescriptor, request.info, System.currentTimeMillis())
            val shortfall = shortfallOf(wav, if (isWhole) end else DecodeEnd.BROKEN)
            checkpoint.checkActive() // 여기까지가 그만둘 수 있는 자리다.
            withContext(NonCancellable) { register(request, wav, shortfall, createdAt, audio.length() + original.length()) }
            ImportStatus.Done(wav.durationMillis, shortfall)
        }
    }

    /**
     * 자리를 옮겨 가며 읽을 수 없는 파일은 [copy] 에 먼저 받아 그것을 읽는다.
     *
     * 급한 일이 있어도 받는 것은 쉬지 않고 늦추기만 한다. 오래 세워 두면 흘려 주던 앱이 연결을 잃어 파일이 잘릴 수 있다.
     *
     * @return 읽을 파일과, 끝까지 받았는지.
     */
    private fun ParcelFileDescriptor.seekable(
        copy: File,
        declaredSize: Long?,
        space: SpaceGuard,
        checkpoint: Checkpoint,
    ): Pair<ParcelFileDescriptor, Boolean> {
        if (canSeek()) return this to true
        val isWhole = use {
            copyBytes(it, copy, space, checkpoint::slowDown)
            it.hasSentAll() && copy.length() >= (declaredSize ?: 0)
        }
        return ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY) to isWhole
    }

    /** 흘려 주던 앱이 죽거나 도중에 그만두어도 읽는 쪽에는 파일이 끝난 것으로만 보인다. 까닭은 따로 물어야 나온다. */
    private fun ParcelFileDescriptor.hasSentAll(): Boolean = try {
        checkError()
        true
    } catch (_: ParcelFileDescriptor.FileDescriptorDetachedException) {
        true // 다른 것이 이어받아 쓴 것이라 끝을 모를 뿐이다.
    } catch (_: IOException) {
        false
    }

    private fun decode(
        source: FileDescriptor,
        target: File,
        space: SpaceGuard,
        checkpoint: Checkpoint,
        onProgress: (ImportStatus.Working) -> Unit,
    ): Pair<DecodedWav, DecodeEnd> {
        var reportedAt = 0L
        val report = { decoded: Long, declared: Long? ->
            val now = System.nanoTime()
            if (now - reportedAt >= REPORT_EVERY_NANOS) {
                reportedAt = now
                onProgress(ImportStatus.Working(decoded, declared?.takeIf { it > 0 && it >= decoded }?.let { decoded.toFloat() / it }))
            }
        }
        MonoWavSink(target, space, checkpoint::rest, report).use { sink ->
            val end = decoder.decode(source, sink, checkpoint::rest)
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
        checkpoint: Checkpoint,
    ) {
        val size = source.statSize
        val isWanted = isWorthKeeping(size, wavBytes) && source.fileDescriptor.isSoundOnly()
        val isKept = isWanted && (original.exists() || space.hasRoomFor(size)) && try {
            if (!original.exists()) copyBytes(source, original, space) { checkpoint.rest() }
            original.length() == size
        } catch (_: IOException) {
            false
        }
        if (!isKept) original.delete()
    }

    /** @param onCopied 조각마다 그 크기로 부른다. */
    private fun copyBytes(source: ParcelFileDescriptor, target: File, space: SpaceGuard, onCopied: (Int) -> Unit) {
        // 이 스트림은 닫지 않는다. 파일의 주인은 source 다.
        val input = FileInputStream(source.fileDescriptor)
        if (source.canSeek()) input.channel.position(0)
        val buffer = ByteArray(COPY_BYTES)
        FileOutputStream(target).use { output ->
            while (true) {
                val count = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    throw ImportException(ImportProblem.UNREADABLE, e)
                }
                if (count < 0) break
                space.spend(count)
                output.write(buffer, 0, count)
                onCopied(count)
            }
            output.fd.sync()
        }
    }

    private suspend fun register(request: ImportRequest, wav: DecodedWav, shortfall: Shortfall?, createdAt: Long, sizeBytes: Long) {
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
            "$IMPORT_PROFILE_PREFIX${info.extension} rate=${source.sampleRateHz} channels=${source.channels} encoding=${source.encoding}",
        )
        // 가져온 결과를 못 보고 지나가도 녹음 안에 남는다.
        shortfall?.let { repository.addGap(id, Gap(wav.durationMillis, it.lostMillis(wav.durationMillis), GapKind.SOURCE_CUT)) }
        repository.finish(id, wav.durationMillis, sizeBytes)
    }

    /** 얼마나 모자란지 모르면 0. */
    private fun Shortfall.lostMillis(durationMillis: Long): Long = when (this) {
        Shortfall.Broken -> 0
        is Shortfall.Shorter -> declaredMillis - durationMillis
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
    // 압축 형식은 끝을 조각 단위로 맞추고 시계가 조금 다른 기기도 있어 조금은 어긋난다.
    val tolerance = (declared.millis / 100).coerceIn(2_000, 10_000)
    return Shortfall.Shorter(declared.millis).takeIf { declared.millis - wav.durationMillis > tolerance }
}
