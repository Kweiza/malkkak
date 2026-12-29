package app.malgyeol.core.importer.decode

import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * MP3 와 ADTS AAC 처럼 길이가 적혀 있지 않은 소리에서, 추출기가 끝까지 읽었는지를 바이트 수로 가린다.
 *
 * 두 형식은 소리 조각을 차례로 이어 붙인 것이라 앞의 꼬리표(ID3)를 빼면 파일 크기가 곧 소리의 크기다.
 */
internal class FedBytes(isAdts: Boolean) {
    /** 추출기는 ADTS 조각의 머리를 떼고 준다. */
    private val strippedPerFrame = if (isAdts) 7 else 0
    private var total = 0L

    fun add(frameBytes: Long) {
        total += frameBytes + strippedPerFrame
    }

    /** 파일 끝의 꼬리표와 조각 사이의 군더더기는 넘어간다. */
    fun isShortOf(soundBytes: Long): Boolean = soundBytes - total > maxOf(SLACK_BYTES, soundBytes / 20)

    private companion object {
        /** 추출기는 다음 조각을 찾아 128KB 까지 뒤진다. 그만큼 못 찾으면 끝이라고 한다. */
        const val SLACK_BYTES = 128 * 1024L
    }
}

/**
 * 소리 조각만 이어 붙인 파일이면 소리의 크기. 앞의 ID3v2 꼬리표를 뺀다. 앨범 그림이 몇 MB 이기도 하다.
 *
 * 영상처럼 다른 것이 함께 든 파일이면 null 이다. 거기서는 소리가 파일의 일부뿐이다.
 */
internal fun elementaryBytes(source: FileDescriptor): Long? = try {
    val channel = FileInputStream(source).channel // 닫지 않는다. 파일의 주인은 부른 쪽이다.
    val head = ByteBuffer.allocate(ID3_HEADER_BYTES)
    val start = id3Bytes(head.array(), channel.read(head, 0))
    head.clear()
    if (channel.read(head, start) >= 2 && isFrameStart(head.get(0), head.get(1))) channel.size() - start else null
} catch (_: IOException) {
    null
}

/** MP3 와 ADTS 조각은 1 이 열한 개 이어진 것으로 시작한다. */
private fun isFrameStart(first: Byte, second: Byte) = first == 0xFF.toByte() && second.toInt() and 0xE0 == 0xE0

/** `ID3` 로 시작하면 꼬리표 전체의 길이. 크기는 7비트씩 네 바이트에 적혀 있다. */
internal fun id3Bytes(head: ByteArray, count: Int): Long {
    if (count < ID3_HEADER_BYTES || !head.decodeToString(0, 3).contentEquals("ID3")) return 0
    val body = (6..9).fold(0L) { size, at -> size shl 7 or (head[at].toLong() and 0x7F) }
    return ID3_HEADER_BYTES + body
}

private const val ID3_HEADER_BYTES = 10
