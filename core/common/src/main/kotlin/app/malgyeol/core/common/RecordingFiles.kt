package app.malgyeol.core.common

import java.io.File

/**
 * 녹음 파일의 자리. 녹음 하나가 폴더 하나다.
 *
 * 폴더 이름이 곧 녹음 id 라서, DB 를 잃어도 폴더만으로 녹음을 다시 등록할 수 있다.
 * 그래서 지울 때는 먼저 이름을 바꿔 표시한다. 지우는 도중에 앱이 죽어도 지운 녹음이 되살아나지 않는다.
 */
class RecordingFiles(private val root: File) {
    fun directory(recordingId: String): File = File(root, recordingId)

    fun audio(recordingId: String): File = File(directory(recordingId), AUDIO_NAME)

    fun waveform(recordingId: String): File = File(directory(recordingId), "waveform.bin")

    /** 밖에서 가져온 파일을 그대로 두는 자리. */
    fun original(recordingId: String, extension: String?): File =
        File(directory(recordingId), "$ORIGINAL_NAME.${extension ?: "bin"}")

    /** 밖에서 가져온 파일 그대로. 이 앱에서 녹음했거나 보관하지 않은 것이면 null. */
    fun storedOriginal(recordingId: String): File? =
        directory(recordingId).listFiles { file -> file.nameWithoutExtension == ORIGINAL_NAME }?.firstOrNull()

    /** 처리하는 동안만 있는 16kHz 소리. 녹음을 지우면 함께 지워진다. */
    fun speech(recordingId: String): File = File(directory(recordingId), SPEECH_NAME)

    /** [speech] 와, 그것을 만들다 만 것과 뒷부분만 만든 것. */
    fun storedSpeech(recordingId: String): List<File> =
        directory(recordingId).listFiles { file -> file.name.startsWith(SPEECH_NAME) }.orEmpty().toList()

    /** 녹음 파일이 있는 모든 id. 지우기로 한 것은 빠진다. */
    fun storedIds(): List<String> =
        directories().filter { !it.name.endsWith(DELETED) && File(it, AUDIO_NAME).isFile }.map(File::getName)

    /** 지우기로 했지만 아직 디스크에 남은 id. */
    fun deletedIds(): List<String> =
        directories().filter { it.name.endsWith(DELETED) }.map { it.name.removeSuffix(DELETED) }

    /** 표시하지 못했으면 false. 파일이 처음부터 없었으면 더 지울 것이 없으니 true. */
    fun markDeleted(recordingId: String): Boolean {
        val directory = directory(recordingId)
        return directory.renameTo(File(root, recordingId + DELETED)) || !directory.exists()
    }

    /** 표시해 둔 것을 지운다. 남은 것이 있으면 false. */
    fun purge(recordingId: String): Boolean = File(root, recordingId + DELETED).deleteRecursively()

    /** 녹음 하나가 디스크에서 쓰는 크기. DB 에 적힌 크기는 뒤에 더하거나 지운 파일을 모른다. */
    fun size(recordingId: String): Long = directory(recordingId).usedBytes()

    private fun directories(): List<File> = root.listFiles(File::isDirectory).orEmpty().toList()

    private companion object {
        const val AUDIO_NAME = "audio.wav"
        const val SPEECH_NAME = "speech16k.wav"
        const val ORIGINAL_NAME = "original"
        const val DELETED = ".deleted"
    }
}

/** 안에 든 파일을 모두 더한 크기. */
fun File.usedBytes(): Long = walk().filter(File::isFile).sumOf(File::length)
