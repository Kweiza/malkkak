package app.malgyeol.core.importer

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException

/**
 * 가져온 파일을 그대로 함께 둘 만한 크기인지.
 *
 * 해독한 WAV 는 재생과 전사에 꼭 있어야 하고 48kHz 에서 한 시간에 346MB 다. 휴대폰 녹음은 128kbps 면 58MB,
 * 256kbps 면 115MB 라 그대로 두어도 1.2~1.3배이고, 받은 그대로(스테레오, 원래 압축) 내보낼 수 있다.
 * 무손실 파일은 몇 배로 커지는데 말소리로는 WAV 보다 나을 것이 없다. 그래서 WAV 의 절반까지만 둔다.
 */
internal fun isWorthKeeping(originalBytes: Long, wavBytes: Long): Boolean = originalBytes * 2 <= wavBytes

/**
 * 소리와 글(자막, 장 제목)만 들었는지. 아니면 작아도 원본을 두지 않고, 두었더라도 내보내지 않는다.
 * 「원본 오디오」를 고른 사람은 소리만 보내는 줄 알아서, 얼굴이나 화면까지 함께 가면 안 된다.
 *
 * 영상 그릇에 소리만 든 파일이 있어 이름이 아니라 트랙을 본다. 앨범 그림은 트랙이 아니라 걸리지 않는다.
 * 영상을 찾지 않고 아는 것만 들었는지 본다. MP4 와 MOV 에서 추출기는 모르는 영상을 `application/octet-stream` 이라고만 한다.
 * 같은 까닭으로 열지 못하는 파일도 아니라고 한다.
 *
 * 남은 틈: Matroska 에서는 모르는 영상(FFV1 따위)을 목록에서 아예 빼서 소리만 든 것과 가릴 수 없다.
 */
internal fun FileDescriptor.isSoundOnly(): Boolean {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(this)
        (0 until extractor.trackCount).all { track ->
            val mime = extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME).orEmpty()
            mime.startsWith("audio/") || mime.startsWith("text/")
        }
    } catch (_: Exception) {
        false // 모르는 파일이면 IOException 이고, 깨졌으면 여러 RuntimeException 이 온다.
    } finally {
        extractor.release()
    }
}

/** 함께 둔 원본에 쓴다. 영상을 가리기 전의 판이 둔 것이 아직 남아 있을 수 있다. */
fun File.isSoundOnly(): Boolean = try {
    FileInputStream(this).use { it.fd.isSoundOnly() }
} catch (_: IOException) {
    false
}
