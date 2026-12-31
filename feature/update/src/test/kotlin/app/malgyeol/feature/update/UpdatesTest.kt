package app.malgyeol.feature.update

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.malgyeol.core.common.Edits
import app.malgyeol.core.common.SettingsFile
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdatesTest {
    @get:Rule val folder = TemporaryFolder()

    private object Paper : Edits {
        /** 저장공간이 꽉 찼다. */
        var isFull = false

        /** 있으면 적는 일이 이것을 기다린다. */
        var gate: CompletableDeferred<Unit>? = null

        override fun launch(edit: suspend () -> Unit) = error("부르지 않는다")
        override suspend fun <T : Any> run(edit: suspend () -> T): T? = quietly(edit)
        override suspend fun <T : Any> quietly(edit: suspend () -> T): T? = try {
            gate?.await()
            if (isFull) throw IOException() else edit()
        } catch (_: IOException) {
            null
        }
    }

    private var now = 1_800_000_000_000
    private var asked = 0

    /** 서버가 알려 줄 가장 새 버전. null 이면 답을 듣지 못한다. */
    private var latest: String? = "1.2.0"
    private var server = ReleaseServer { asked++; latest?.let(AppVersion::parse) }

    private val settings by lazy {
        Paper.isFull = false
        Paper.gate = null
        UpdateSettings(SettingsFile(PreferenceDataStoreFactory.create { folder.root.resolve("update.preferences_pb") }, Paper))
    }

    /** 앱을 켠다. 새로 깐 앱은 남겨 둔 것을 그대로 물려받는다. */
    private fun app(version: String = "1.1.0") =
        Updates(settings, { server.latest() }, InstalledApp(version), CoroutineScope(Dispatchers.Default)) { now }

    private suspend fun Updates.announced(): String? = record.first().toAnnounce(installed)?.toString()

    private fun pass(time: Duration) {
        now += time.inWholeMilliseconds
    }

    @Test
    fun `처음 켜면 묻고, 그 뒤로는 하루에 한 번만 묻는다`() = runBlocking<Unit> {
        val app = app()
        app.askIfDue()
        assertThat(asked).isEqualTo(1)
        assertThat(app.announced()).isEqualTo("1.2.0")

        repeat(5) { app.askIfDue() }
        pass(1.days - 1.minutes)
        app.askIfDue()
        app().askIfDue()
        assertThat(asked).isEqualTo(1)

        pass(1.minutes)
        repeat(3) { app.askIfDue() }
        assertThat(asked).isEqualTo(2)
    }

    @Test
    fun `답을 듣지 못하면 점점 물러서고, 듣고 나면 다시 하루에 한 번이다`() = runBlocking<Unit> {
        latest = null
        val app = app()
        app.askIfDue()
        for ((index, wait) in listOf(1.hours, 2.hours, 4.hours, 8.hours, 16.hours, 1.days, 1.days, 1.days).withIndex()) {
            pass(wait - 1.minutes)
            app.askIfDue()
            assertWithMessage("$wait 전").that(asked).isEqualTo(index + 1)
            pass(1.minutes)
            app.askIfDue()
            assertWithMessage("$wait 뒤").that(asked).isEqualTo(index + 2)
        }
        assertThat(app.announced()).isNull()

        latest = "1.2.0"
        pass(1.days)
        app.askIfDue()
        assertThat(app.announced()).isEqualTo("1.2.0")
        asked = 0
        pass(23.hours)
        app.askIfDue()
        assertThat(asked).isEqualTo(0)
        pass(1.hours)
        latest = null
        app.askIfDue()
        pass(1.hours)
        app.askIfDue()
        assertThat(asked).isEqualTo(2)
    }

    @Test
    fun `앞서 들은 것은 답을 듣지 못해도 남는다`() = runBlocking<Unit> {
        app().askIfDue()
        latest = null
        pass(1.days)
        val offline = app()
        offline.askIfDue()
        assertThat(asked).isEqualTo(2)
        assertThat(offline.announced()).isEqualTo("1.2.0")
    }

    @Test
    fun `닫은 버전은 다시 알리지 않고, 더 새것이 나오면 다시 알린다`() = runBlocking<Unit> {
        val app = app()
        app.askIfDue()
        app.dismiss(checkNotNull(AppVersion.parse("1.2.0")))
        assertThat(app.announced()).isNull()
        assertThat(app().announced()).isNull()
        // 설정에서는 여전히 받을 수 있다.
        assertThat(app.record.first().newerThan(app.installed).toString()).isEqualTo("1.2.0")

        pass(1.days)
        app.askIfDue()
        assertThat(app.announced()).isNull()
        latest = "1.10.0"
        pass(1.days)
        app.askIfDue()
        assertThat(app.announced()).isEqualTo("1.10.0")

        // 닫은 것보다 새것을 거둬들여 가장 새 버전이 뒤로 갔다.
        app.dismiss(checkNotNull(AppVersion.parse("1.10.0")))
        latest = "1.2.0"
        pass(1.days)
        app.askIfDue()
        assertThat(app.announced()).isNull()
    }

    @Test
    fun `새 버전을 깔면 묻지 않아도 알림이 사라진다`() = runBlocking<Unit> {
        app("1.1.0").askIfDue()
        assertThat(app("1.1.0").announced()).isEqualTo("1.2.0")
        assertThat(app("1.2.0").announced()).isNull()
        assertThat(app("1.2.0-debug").announced()).isNull()
        assertThat(app("1.3.0").announced()).isNull()
        // 제 버전을 모르면 새것인지도 모른다.
        assertThat(app("모름").announced()).isNull()
        assertThat(asked).isEqualTo(1)
    }

    @Test
    fun `끄면 묻지도 알리지도 않지만 손으로는 확인할 수 있다`() = runBlocking<Unit> {
        val app = app()
        app.askIfDue()
        app.setOn(false)
        assertThat(app.announced()).isNull()
        pass(30.days)
        app.askIfDue()
        assertThat(asked).isEqualTo(1)

        latest = "1.3.0"
        assertThat(app.askNow()).isTrue()
        assertThat(app.record.first().newerThan(app.installed).toString()).isEqualTo("1.3.0")
        assertThat(app.announced()).isNull()
        app.setOn(true)
        assertThat(app.announced()).isEqualTo("1.3.0")
    }

    @Test
    fun `손으로 확인하면 하루가 지나지 않았어도 묻고, 저절로 묻는 것은 거기서부터 하루를 센다`() = runBlocking<Unit> {
        val app = app()
        app.askIfDue()
        pass(12.hours)
        assertThat(app.askNow()).isTrue()
        pass(12.hours)
        app.askIfDue()
        assertThat(asked).isEqualTo(2)
        latest = null
        assertThat(app.askNow()).isFalse()
    }

    @Test
    fun `시계를 뒤로 돌려도 확인이 멈추지 않는다`() = runBlocking<Unit> {
        val app = app()
        pass(3650.days)
        app.askIfDue()
        pass((-3650).days)
        repeat(3) { app.askIfDue() }
        assertThat(asked).isEqualTo(2)
    }

    @Test
    fun `묻는 도중에 앱이 꺼지면 다음에 켤 때 곧바로 되풀이하지 않는다`() = runBlocking<Unit> {
        val process = CoroutineScope(Dispatchers.Default)
        val isAsking = CompletableDeferred<Unit>()
        val never = CompletableDeferred<AppVersion?>()
        val app = Updates(settings, { isAsking.complete(Unit); never.await() }, InstalledApp("1.1.0"), process) { now }
        val asking = launch { app.askIfDue() }
        isAsking.await()
        asking.cancelAndJoin()

        app().askIfDue()
        assertThat(asked).isEqualTo(0)
        pass(1.hours)
        app().askIfDue()
        assertThat(asked).isEqualTo(1)
    }

    @Test
    fun `남길 수 없으면 묻지 않는다`() = runBlocking<Unit> {
        val app = app()
        app.record.first()
        Paper.isFull = true
        repeat(3) { app.askIfDue() }
        assertThat(app.askNow()).isFalse()
        assertThat(asked).isEqualTo(0)
    }

    @Test
    fun `함께 물어도 한 번만 묻는다`() = runBlocking<Unit> {
        val app = app()
        app.record.first()
        // 물은 때를 적기 전에 모두 「물을 때가 되었다」고 보게 한다. 차례를 세우지 않으면 셋 다 묻는다.
        val gate = CompletableDeferred<Unit>().also { Paper.gate = it }
        val asking = List(3) { launch { app.askIfDue() } }
        delay(300)
        gate.complete(Unit)
        asking.joinAll()
        assertThat(asked).isEqualTo(1)
    }

    @Test
    fun `시킨 화면이 먼저 닫혀도 들은 답은 남는다`() = runBlocking<Unit> {
        val isAsking = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<AppVersion?>()
        server = ReleaseServer { isAsking.complete(Unit); answer.await() }
        val app = app()
        val screen = launch { app.askIfDue() }
        isAsking.await()
        screen.cancelAndJoin()
        answer.complete(AppVersion.parse("1.2.0"))
        assertThat(app.record.first { it.latest != null }.toAnnounce(app.installed).toString()).isEqualTo("1.2.0")
    }

    @Test
    fun `설정 파일을 읽지 못하면 묻지도 알리지도 않고 튕기지도 않는다`() = runBlocking<Unit> {
        val unreadable = folder.root.resolve("update.preferences_pb").apply { mkdir() }
        val app = app()
        app.askIfDue()
        assertThat(app.askNow()).isFalse()
        assertThat(app.announced()).isNull()
        assertThat(asked).isEqualTo(0)
        assertThat(unreadable.isDirectory).isTrue()
    }
}
