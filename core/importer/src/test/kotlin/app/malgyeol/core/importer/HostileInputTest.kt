package app.malgyeol.core.importer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.ParcelFileDescriptor
import app.malgyeol.core.importer.decode.FedBytes
import app.malgyeol.core.importer.decode.elementaryBytes
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 다른 앱이 건넨 이상한 부름과 파일. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HostileInputTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `이 앱이 모르는 물건이 담긴 공유는 받은 것이 없는 셈이다`() {
        val extras = bundleWithUnknownParcelable(Intent.EXTRA_STREAM)
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            assertThat(Intent(action).putExtras(Bundle(extras)).sharedUris()).isEmpty()
        }
        val uri = Uri.parse("content://a/1")
        assertThat(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uri).sharedUris()).containsExactly(uri)
    }

    /** 다른 프로세스에서 온 것처럼 아직 풀지 않은 꼴로 만든다. */
    private fun bundleWithUnknownParcelable(key: String): Bundle {
        val value = Parcel.obtain().apply { writeString("app.stranger.Thing"); writeInt(1) }
        val map = Parcel.obtain().apply {
            writeInt(1)
            writeString(key)
            writeInt(4) // Parcel.VAL_PARCELABLE
            writeInt(value.dataSize())
            appendFrom(value, 0, value.dataSize())
        }
        val whole = Parcel.obtain().apply {
            writeInt(map.dataSize())
            writeInt(0x4C444E42) // BaseBundle.BUNDLE_MAGIC
            appendFrom(map, 0, map.dataSize())
            setDataPosition(0)
        }
        return checkNotNull(whole.readBundle(javaClass.classLoader))
    }

    private fun bytesOf(vararg parts: ByteArray): Long? {
        val file = File(folder.root, "sound").apply { writeBytes(parts.reduce(ByteArray::plus)) }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { elementaryBytes(it.fileDescriptor) }
    }

    @Test
    fun `소리 조각만 든 파일에서 앞의 꼬리표를 뺀 크기를 안다`() {
        val frame = byteArrayOf(0xFF.toByte(), 0xFB.toByte()) + ByteArray(998)
        val tag = "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 2, 1) + ByteArray(257)
        assertThat(bytesOf(frame)).isEqualTo(1_000)
        assertThat(bytesOf(tag, frame)).isEqualTo(1_000)
        assertThat(bytesOf("\u0000\u0000\u0000 ftypisom".toByteArray(), frame)).isNull()
        assertThat(bytesOf(ByteArray(0))).isNull()
    }

    @Test
    fun `읽은 양이 크게 모자랄 때만 잘렸다고 본다`() {
        fun isShort(fed: Long, whole: Long, isAdts: Boolean = false) = FedBytes(isAdts).apply { repeat(100) { add(fed / 100) } }.isShortOf(whole)
        assertThat(isShort(fed = 10_000_000, whole = 10_000_000)).isFalse()
        assertThat(isShort(fed = 9_600_000, whole = 10_000_000)).isFalse()
        assertThat(isShort(fed = 5_000_000, whole = 10_000_000)).isTrue()
        assertThat(isShort(fed = 1_000, whole = 100_000)).isFalse()
        assertThat(isShort(fed = 0, whole = 131_772, isAdts = true)).isFalse()
    }
}
