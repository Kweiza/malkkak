package app.malgyeol.core.modelmanager.install

import android.content.Context
import android.os.storage.StorageManager
import android.util.Log
import app.malgyeol.core.common.withoutMessage
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

internal class DeviceSpace(
    context: Context,
    private val directory: File,
    private val allocatable: StorageManager.(File) -> Long = { getAllocatableBytes(getUuidForPath(it)) },
) : ModelSpace {
    private val storage = context.getSystemService(StorageManager::class.java)

    /** 시스템이 답하지 못하면 파일 시스템이 아는 만큼으로 센다. 비울 수 있는 캐시가 빠져 적게 나올 뿐이다. */
    override fun available(): Long {
        val place = directory.existing()
        return try {
            storage.allocatable(place)
        } catch (e: IOException) {
            Log.w("DeviceSpace", "남은 공간을 시스템에서 알 수 없다: ${e.withoutMessage()}")
            place.usableSpace
        }
    }

    override fun allocate(file: RandomAccessFile, size: Long) = storage.allocateBytes(file.fd, size)

    private fun File.existing(): File = generateSequence(this, File::getParentFile).first(File::exists)
}
