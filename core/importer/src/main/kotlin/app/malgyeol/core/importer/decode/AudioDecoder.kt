package app.malgyeol.core.importer.decode

import java.io.FileDescriptor
import java.nio.ByteBuffer

/** 해독기가 내놓는 소리의 모양. */
internal data class PcmLayout(
    val sampleRateHz: Int,
    val channels: Int,
    /** `AudioFormat.CHANNEL_OUT_*`. 모르면 0. */
    val channelMask: Int,
    val encoding: PcmEncoding,
)

internal enum class PcmEncoding(val bytes: Int) { U8(1), S16(2), S24(3), S32(4), FLOAT(4) }

/**
 * 파일이 말하는 길이. 맞는다는 보장은 없다.
 *
 * @property isEstimated 적혀 있는 값이 아니라 파일 크기로 어림한 것이다. MP3 와 ADTS AAC 가 그렇다.
 */
internal data class DeclaredLength(val micros: Long, val isEstimated: Boolean) {
    val millis: Long get() = micros / 1000
}

/** 해독한 소리를 받는 쪽. 부르는 차례는 [begin], [format], 그 뒤로 [pcm] 여러 번이다. */
internal interface DecodedAudio {
    /** @param declared 알 수 없으면 null. */
    fun begin(declared: DeclaredLength?)

    /** 소리가 이어지는 도중에 다시 불릴 수 있다. */
    fun format(layout: PcmLayout)

    /** @param presentationMicros 파일의 시간축에서 이 조각이 놓이는 자리. */
    fun pcm(bytes: ByteBuffer, presentationMicros: Long)
}

internal enum class DecodeEnd {
    /** 파일의 끝까지 갔다. */
    COMPLETE,

    /** 도중에 해독기가 더 나아가지 못했다. 그 앞까지는 받는 쪽에 넘어가 있다. */
    BROKEN,
}

/** 기기가 풀 수 있는 소리와 영상 파일에서 소리를 차례로 꺼낸다. 전체를 메모리에 올리지 않는다. */
internal fun interface AudioDecoder {
    /**
     * @param source 처음부터 자리를 옮겨 가며 읽을 수 있는 파일.
     * @param checkpoint 조각마다 부른다. 취소됐으면 예외를 던지고, 쉬어야 하면 오래 돌아오지 않을 수 있다.
     * @throws ImportException 시작도 하지 못했을 때.
     */
    fun decode(source: FileDescriptor, audio: DecodedAudio, checkpoint: () -> Unit): DecodeEnd
}
