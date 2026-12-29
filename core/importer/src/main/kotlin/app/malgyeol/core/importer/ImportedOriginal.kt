package app.malgyeol.core.importer

import app.malgyeol.core.common.RecordingFiles
import java.io.File

private const val ORIGINAL_NAME = "original"

/** 녹음과 같은 폴더에 있으므로 녹음을 지우면 함께 지워진다. */
internal fun originalIn(directory: File, extension: String?): File = File(directory, "$ORIGINAL_NAME.${extension ?: "bin"}")

/** 밖에서 가져온 파일 그대로. 이 앱에서 녹음했거나 보관하지 않은 것이면 null. */
fun RecordingFiles.importedOriginal(recordingId: String): File? =
    directory(recordingId).listFiles { file -> file.nameWithoutExtension == ORIGINAL_NAME }?.firstOrNull()

/**
 * 가져온 파일을 그대로 함께 둘지.
 *
 * 해독한 WAV 는 재생과 전사에 꼭 있어야 하고 48kHz 에서 한 시간에 346MB 다. 휴대폰 녹음은 128kbps 면 58MB,
 * 256kbps 면 115MB 라 그대로 두어도 1.2~1.3배이고, 받은 그대로(스테레오, 원래 압축) 내보낼 수 있다.
 * 영상과 무손실 파일은 몇 배로 커지는데 말소리로는 WAV 보다 나을 것이 없다. 그래서 WAV 의 절반까지만 둔다.
 */
internal fun isWorthKeeping(originalBytes: Long, wavBytes: Long): Boolean = originalBytes * 2 <= wavBytes
