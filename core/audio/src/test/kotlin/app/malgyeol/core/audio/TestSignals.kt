package app.malgyeol.core.audio

import kotlin.math.PI
import kotlin.math.sin

/** 표본마다 값이 달라, 하나라도 빠지거나 자리가 바뀌면 비교에서 드러나는 신호. */
fun countingPcm(firstFrame: Long, frames: Int): ByteArray = pcm(frames) { ((firstFrame + it) % 60_000 - 30_000).toInt() }

fun sinePcm(format: PcmFormat, frames: Int, amplitude: Double, hz: Double = 440.0): ByteArray =
    pcm(frames) { (sin(2 * PI * hz * it / format.sampleRateHz) * amplitude * 32767).toInt() }

private fun pcm(frames: Int, sample: (Int) -> Int): ByteArray {
    val bytes = ByteArray(frames * 2)
    for (i in 0 until frames) {
        val value = sample(i)
        bytes[2 * i] = value.toByte()
        bytes[2 * i + 1] = (value shr 8).toByte()
    }
    return bytes
}
