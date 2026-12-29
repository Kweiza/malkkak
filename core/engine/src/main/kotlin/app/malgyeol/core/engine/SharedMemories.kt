package app.malgyeol.core.engine

import android.os.SharedMemory
import java.nio.ByteBuffer

/** Binder 로 바로 보내기에 큰 것을 담는다. 다 보낸 뒤에 닫는다. */
internal fun ByteArray.toSharedMemory(name: String): SharedMemory = SharedMemory.create(name, size).also {
    val mapped = it.mapReadWrite()
    mapped.put(this)
    SharedMemory.unmap(mapped)
}

internal fun SharedMemory.readBytes(count: Int = size): ByteArray {
    val mapped: ByteBuffer = mapReadOnly()
    try {
        return ByteArray(count).also(mapped::get)
    } finally {
        SharedMemory.unmap(mapped)
    }
}
