package app.malgyeol.core.importer.decode

import java.nio.ByteBuffer

/**
 * 여러 채널을 하나로 합친다. 값은 -1 ~ 1 이고, 무게의 합이 1 이라 합친 소리가 넘치지 않는다.
 *
 * 5.1 같은 입체 음향은 말이 가운데 채널에 있다. ITU-R BS.775 의 비율로 섞고 저음 채널은 뺀다(ffmpeg 도 같다).
 */
internal class MonoMixer(private val layout: PcmLayout) {
    private val weights = weightsOf(layout.channels, layout.channelMask)
    private var samples = FloatArray(0)
    private var shorts = ShortArray(0)

    /** 합친 표본. 다음 [mix] 때 다시 쓴다. */
    var mono = FloatArray(0)
        private set

    /** [bytes] 의 남은 것을 모두 합쳐 [mono] 에 두고 프레임 수를 돌려준다. */
    fun mix(bytes: ByteBuffer): Int {
        val frames = bytes.remaining() / (layout.channels * layout.encoding.bytes)
        read(bytes, frames * layout.channels)
        if (mono.size < frames) mono = FloatArray(frames)
        if (layout.channels == 1) {
            samples.copyInto(mono, 0, 0, frames)
            return frames
        }
        var at = 0
        for (frame in 0 until frames) {
            var sum = 0f
            for (weight in weights) sum += samples[at++] * weight
            mono[frame] = sum
        }
        return frames
    }

    private fun read(bytes: ByteBuffer, count: Int) {
        if (samples.size < count) samples = FloatArray(count)
        val start = bytes.position()
        when (layout.encoding) {
            PcmEncoding.S16 -> {
                if (shorts.size < count) shorts = ShortArray(count)
                bytes.asShortBuffer().get(shorts, 0, count)
                for (i in 0 until count) samples[i] = shorts[i] / 32_768f
            }
            PcmEncoding.FLOAT -> bytes.asFloatBuffer().get(samples, 0, count)
            PcmEncoding.U8 -> for (i in 0 until count) samples[i] = ((bytes.get(start + i).toInt() and 0xFF) - 128) / 128f
            PcmEncoding.S24 -> for (i in 0 until count) {
                val at = start + i * 3
                val low = (bytes.get(at).toInt() and 0xFF) or ((bytes.get(at + 1).toInt() and 0xFF) shl 8)
                samples[i] = (low or (bytes.get(at + 2).toInt() shl 16)) / 8_388_608f
            }
            PcmEncoding.S32 -> for (i in 0 until count) samples[i] = bytes.getInt(start + i * 4) / 2_147_483_648f
        }
    }

    companion object {
        // 값은 android.media.AudioFormat.CHANNEL_OUT_* 와 같다. 채널은 이 비트의 차례대로 놓인다.
        private const val FRONT_LEFT = 0x4
        private const val FRONT_RIGHT = 0x8
        private const val FRONT_CENTER = 0x10
        private const val LOW_FREQUENCY = 0x20
        private const val MASK_5_1 = 0xFC
        private const val MASK_7_1 = 0x18FC

        private const val SIDE_WEIGHT = 0.5f
        private const val FRONT_WEIGHT = 0.70710677f

        internal fun weightsOf(channels: Int, declaredMask: Int): FloatArray {
            val mask = when {
                declaredMask.countOneBits() == channels -> declaredMask
                channels == 6 -> MASK_5_1
                channels == 8 -> MASK_7_1
                else -> 0
            }
            val raw = if (mask == 0) FloatArray(channels) { 1f } else {
                (0 until Int.SIZE_BITS).map { 1 shl it }.filter { mask and it != 0 }.map(::weightOf).toFloatArray()
            }
            val sum = raw.sum()
            return FloatArray(channels) { if (sum == 0f) 1f / channels else raw[it] / sum }
        }

        private fun weightOf(position: Int): Float = when (position) {
            FRONT_CENTER -> 1f
            FRONT_LEFT, FRONT_RIGHT -> FRONT_WEIGHT
            LOW_FREQUENCY -> 0f
            else -> SIDE_WEIGHT
        }
    }
}
