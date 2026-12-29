package app.malgyeol.core.modelmanager.install

import android.content.Context
import android.os.storage.StorageManager
import java.io.File
import java.io.RandomAccessFile

internal class DeviceSpace(context: Context, private val directory: File) : ModelSpace {
    private val storage = context.getSystemService(StorageManager::class.java)

    override fun available(): Long = storage.getAllocatableBytes(storage.getUuidForPath(directory.existing()))

    override fun allocate(file: RandomAccessFile, size: Long) = storage.allocateBytes(file.fd, size)

    private fun File.existing(): File = generateSequence(this, File::getParentFile).first(File::exists)
}
