package app.malgyeol.core.importer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.content.IntentCompat
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 공유 메뉴에서 파일을 받는 자리. 보이는 것 없이 가져오기를 부탁하고 앱을 연다.
 *
 * 앱의 본 화면이 직접 받지 않는 까닭은, 그러면 본 화면이 파일을 건넨 앱의 작업 안에 하나 더 생기기 때문이다.
 */
@AndroidEntryPoint
class ShareReceiverActivity : ComponentActivity() {
    @Inject lateinit var importer: Importer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        importer.receive(intent.sharedUris())
        packageManager.getLaunchIntentForPackage(packageName)?.let(::startActivity)
        finish()
    }
}

/** 밖에 열린 화면이라 누구든 아무것이나 담아 부를 수 있다. 풀 수 없는 것이 들어 있으면 받은 것이 없는 셈이다. */
internal fun Intent.sharedUris(): List<Uri> = try {
    when (action) {
        Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE ->
            IntentCompat.getParcelableArrayListExtra(this, Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filterNotNull()
        else -> emptyList()
    }
} catch (_: RuntimeException) {
    // BadParcelableException 말고도 담긴 것의 해독 코드가 무엇이든 던질 수 있다.
    emptyList()
}
