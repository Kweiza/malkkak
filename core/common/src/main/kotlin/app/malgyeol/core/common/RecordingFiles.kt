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
    fun speech(recordingId: String): File = File(directory(recordingId), "speech16k.wav")

    /** 녹음 파일이 있는 모든 id. 지우기로 한 것은 빠진다. */
    fun storedIds(): List<String> =
        directories().filter { !it.name.endsWith(DELETED) && File(it, AUDIO_NAME).isFile }.map(File::getName)

    /** 지우기로 했지만 아직 디스크에 남은 id. */
    fun deletedIds(): List<String> =
        directories().filter { it.name.endsWith(DELETED) }.map { it.name.removeSuffix(DELETED) }

    fun markDeleted(recordingId: String) {
        directory(recordingId).renameTo(File(root, recordingId + DELETED))
    }

    fun purge(recordingId: String) {
        File(root, recordingId + DELETED).deleteRecursively()
    }

    private fun directories(): List<File> = root.listFiles(File::isDirectory).orEmpty().toList()

    private companion object {
        const val AUDIO_NAME = "audio.wav"
        const val ORIGINAL_NAME = "original"
        const val DELETED = ".deleted"
    }
}
