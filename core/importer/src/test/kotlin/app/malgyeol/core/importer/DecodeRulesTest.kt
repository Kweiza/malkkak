package app.malgyeol.core.importer

import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.importer.decode.DeclaredLength
import app.malgyeol.core.importer.decode.MonoMixer
import app.malgyeol.core.importer.decode.MonoWavSink
import app.malgyeol.core.importer.decode.PcmEncoding
import app.malgyeol.core.importer.decode.PcmLayout
import app.malgyeol.core.importer.decode.Timeline
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DecodeRulesTest {
    @get:Rule val folder = TemporaryFolder()

    private fun bytes(size: Int, fill: ByteBuffer.() -> Unit): ByteBuffer =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).apply { flip() }

    private fun mixed(layout: PcmLayout, bytes: ByteBuffer): List<Float> {
        val mixer = MonoMixer(layout)
        val frames = mixer.mix(bytes)
        return mixer.mono.take(frames)
    }

    @Test
    fun `다섯 가지 표본 형식을 같은 값으로 읽는다`() {
        fun one(encoding: PcmEncoding) = PcmLayout(48_000, 1, 0, encoding)
        assertThat(mixed(one(PcmEncoding.S16), bytes(4) { putShort(-16_384); putShort(32_767) }))
            .containsExactly(-0.5f, 32_767 / 32_768f).inOrder()
        assertThat(mixed(one(PcmEncoding.U8), bytes(2) { put(64); put(128.toByte()) })).containsExactly(-0.5f, 0f).inOrder()
        assertThat(mixed(one(PcmEncoding.S24), bytes(6) { put(byteArrayOf(0, 0, 0xC0.toByte(), 1, 0, 0)) }))
            .containsExactly(-0.5f, 1 / 8_388_608f).inOrder()
        assertThat(mixed(one(PcmEncoding.S32), bytes(4) { putInt(Int.MIN_VALUE / 2) })).containsExactly(-0.5f)
        assertThat(mixed(one(PcmEncoding.FLOAT), bytes(4) { putFloat(-0.5f) })).containsExactly(-0.5f)
    }

    @Test
    fun `버퍼의 앞부분을 건너뛰고 남은 것만, 잘린 프레임은 빼고 읽는다`() {
        val buffer = bytes(11) { repeat(5) { putShort((it * 1024).toShort()) }; put(7) }
        buffer.position(2)
        assertThat(mixed(PcmLayout(48_000, 2, 0, PcmEncoding.S16), buffer)).containsExactly(1.5f / 32, 3.5f / 32).inOrder()
    }

    @Test
    fun `합친 소리는 넘치지 않고 5_1 은 가운데가 가장 크고 저음 채널은 빠진다`() {
        assertThat(MonoMixer.weightsOf(1, 0).toList()).containsExactly(1f)
        assertThat(MonoMixer.weightsOf(2, 0xC).toList()).containsExactly(0.5f, 0.5f)
        assertThat(MonoMixer.weightsOf(3, 0).toList()).containsExactly(1 / 3f, 1 / 3f, 1 / 3f)
        val surround = MonoMixer.weightsOf(6, 0xFC).toList()
        assertThat(surround).isEqualTo(MonoMixer.weightsOf(6, 0).toList())
        assertThat(surround[2]).isEqualTo(surround.max())
        assertThat(surround[3]).isEqualTo(0f)
        for (channels in 1..12) assertThat(MonoMixer.weightsOf(channels, 0).sum()).isWithin(1e-5f).of(1f)
        // 저음 채널 하나뿐인 이상한 파일도 무음이 되지 않는다.
        assertThat(MonoMixer.weightsOf(1, 0x20).toList()).containsExactly(1f)
    }

    /** 조각(시각, 길이)을 차례로 넣어 나온 무음. 단위는 ms. */
    private fun gaps(vararg pieces: Pair<Long, Long>, end: Long? = 1_000_000): List<Long> {
        val timeline = Timeline()
        return pieces.map { (at, length) -> timeline.gapBefore(at * 1000, length * 1000, end?.times(1000)) / 1000 }
    }

    @Test
    fun `이어진 소리와 앞의 작은 지연에는 무음을 넣지 않는다`() {
        assertThat(gaps(0L to 20L, 20L to 20L, 40L to 20L)).containsExactly(0L, 0L, 0L)
        // 앞의 두 조각은 해독기가 덧붙은 무음을 잘라 내 짧다.
        assertThat(gaps(0L to 0L, 21L to 16L, 64L to 21L, 85L to 21L).sum()).isEqualTo(0)
    }

    @Test
    fun `늦게 시작하거나 도중에 뛴 만큼 무음을 넣는다`() {
        assertThat(gaps(500L to 20L, 520L to 20L, 3_540L to 20L, 3_560L to 20L)).containsExactly(500L, 0L, 3_000L, 0L).inOrder()
    }

    @Test
    fun `여러 조각이 같은 시각을 달고 오다 한꺼번에 뛰어도 빈 곳이 아니다`() {
        val page = 50 // 20ms 조각 50개가 한 쪽이고 시각은 쪽마다 한 번만 적힌다.
        val pieces = (0L until 500).map { (it / page) * page * 20 to 20L }
        assertThat(gaps(*pieces.toTypedArray()).sum()).isEqualTo(0)
    }

    @Test
    fun `시계가 조금 느린 파일의 어긋남은 말 사이에 끼우지 않는다`() {
        // 1초마다 1ms 씩 밀려 10분 뒤에는 0.6초가 어긋난다.
        val pieces = (0L until 600).map { it * 1_001 to 1_000L }
        assertThat(gaps(*pieces.toTypedArray()).sum()).isEqualTo(0)
    }

    @Test
    fun `적힌 길이를 넘어 뛰는 시각은 믿지 않는다`() {
        assertThat(gaps(0L to 20L, 90_000L to 20L, 90_020L to 20L, end = 60_000).sum()).isEqualTo(0)
        assertThat(gaps(0L to 20L, 90_000L to 20L, end = null).sum()).isEqualTo(0)
        assertThat(gaps(0L to 20L, 9_020L to 20L, end = null).sum()).isEqualTo(9_000)
    }

    @Test
    fun `적힌 길이 안이어도 무음은 모두 합쳐 한 시간까지만 넣는다`() {
        val hour = 3_600_000L
        val end = 1_000 * hour
        assertThat(gaps(0L to 20L, 900 * hour to 20L, end = end).sum()).isEqualTo(0)
        // 40분씩 두 번이면 두 번째는 넣지 않는다.
        assertThat(gaps(0L to 20L, 2_400_020L to 20L, 4_800_040L to 20L, end = end)).containsExactly(0L, 2_400_000L, 0L).inOrder()
    }

    @Test
    fun `긴 무음을 쓰는 도중에도 그만둘 수 있다`() {
        var seconds = 0
        val target = File(folder.newFolder(), "audio.wav")
        MonoWavSink(target, SpaceGuard { Long.MAX_VALUE }, { if (++seconds > 3) throw CancellationException() }, { _, _ -> }).use { sink ->
            sink.begin(DeclaredLength(3_000_000_000, isEstimated = false))
            sink.format(PcmLayout(48_000, 1, 0, PcmEncoding.S16))
            assertThrows(CancellationException::class.java) { sink.pcm(ByteBuffer.allocate(960), 2_000_000_000) }
        }
        assertThat(target.length()).isLessThan(48_000L * 2 * 4)
    }

    @Test
    fun `시각이 거꾸로 가도 소리는 이어 붙인다`() {
        assertThat(gaps(0L to 1_000L, 200L to 1_000L, 1_200L to 1_000L).sum()).isEqualTo(0)
    }

    @Test
    fun `깨진 머리가 말하는 표본율과 채널 수로 메모리를 잡지 않는다`() {
        fun problemOf(layout: PcmLayout) = MonoWavSink(File(folder.newFolder(), "audio.wav"), SpaceGuard { Long.MAX_VALUE }, {}, { _, _ -> }).use { sink ->
            sink.begin(null)
            runCatching { sink.format(layout) }.exceptionOrNull()?.let { (it as ImportException).problem }
        }
        for (rate in listOf(1, 3_999, 192_001, 47_999 * 3, Int.MAX_VALUE)) {
            assertWithMessage("$rate Hz").that(problemOf(PcmLayout(rate, 1, 0, PcmEncoding.S16))).isEqualTo(ImportProblem.UNSUPPORTED)
        }
        assertThat(problemOf(PcmLayout(48_000, 65_535, 0, PcmEncoding.S16))).isEqualTo(ImportProblem.UNSUPPORTED)
        // 흔치 않아도 낮출 필요가 없는 값은 그대로 받는다.
        for (rate in listOf(7_350, 37_800, 48_000, 96_000, 384_000)) {
            assertWithMessage("$rate Hz").that(problemOf(PcmLayout(rate, 2, 0, PcmEncoding.S16))).isNull()
        }
    }

    @Test
    fun `로그에 적는 예외에는 종류와 자리만 있고 메시지는 없다`() {
        val text = ImportException(ImportProblem.UNREADABLE, IOException("content://media/회의 녹음.m4a")).withoutMessage()
        assertThat(text).contains("ImportException (DecodeRulesTest.kt:")
        assertThat(text).contains("java.io.IOException")
        assertThat(text).doesNotContain("회의")
    }
}
