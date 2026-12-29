package app.malgyeol.core.importer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 화면이 가져오기를 부탁하는 창구. 고르기와 공유 받기가 같은 길을 지난다. */
@Singleton
class Importer @Inject constructor(
    @param:ApplicationContext private val context: Context,
    val queue: ImportQueue,
) {
    private val _hasArrived = MutableStateFlow(false)

    /** 다른 앱이 공유한 파일이 막 들어왔다. 진행 상황이 보이는 화면으로 옮긴 뒤 [acknowledgeArrival] 을 부른다. */
    val hasArrived: StateFlow<Boolean> = _hasArrived.asStateFlow()

    fun acknowledgeArrival() {
        _hasArrived.value = false
    }

    /** 앱이 화면에 있을 때 부른다. 백그라운드에서는 시스템이 서비스를 시작하지 못하게 한다. */
    fun start(uris: List<Uri>, folderId: Long?) {
        // 한 번에 넘길 수 있는 양에 한도(약 1MB)가 있다. 수백 개를 골라도 되게 나눠 보낸다.
        uris.chunked(URIS_PER_CALL).forEach { send(it, folderId) }
    }

    private fun send(uris: List<Uri>, folderId: Long?) {
        try {
            context.startForegroundService(ImportService.intent(context, uris, folderId, passPermission = true))
        } catch (_: SecurityException) {
            // 읽을 권한 없이 주소만 건넨 앱이 있다. 하나씩 보내 그 파일만 「읽을 수 없다」고 나오게 한다.
            if (uris.size > 1) return uris.forEach { send(listOf(it), folderId) }
            context.startForegroundService(ImportService.intent(context, uris, folderId, passPermission = false))
        }
    }

    internal fun receive(uris: List<Uri>) {
        // 다른 앱의 파일은 content 주소로만 온다. file 주소를 받으면 이 앱만 읽을 수 있는 파일을 가리킬 수 있다.
        val readable = uris.distinct().filter { it.scheme == ContentResolver.SCHEME_CONTENT }
        if (readable.isEmpty()) return
        start(readable, folderId = null)
        _hasArrived.value = true
    }

    private companion object {
        const val URIS_PER_CALL = 100
    }
}
