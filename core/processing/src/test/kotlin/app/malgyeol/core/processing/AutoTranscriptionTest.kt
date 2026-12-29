package app.malgyeol.core.processing

import android.Manifest
import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.os.Process
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.MalgyeolDatabase
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 녹음이 끝난 뒤 줄이 어떻게 서는지. 실제로 돌리는 서비스는 시작했는지만 본다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutoTranscriptionTest {
    @get:Rule val folder = TemporaryFolder()
    private val app: Application = RuntimeEnvironment.getApplication()
    private lateinit var database: MalgyeolDatabase
    private val files by lazy { RecordingFiles(folder.newFolder("recordings")) }
    private val recordings by lazy { RecordingRepository(database, ProcessSession("시험"), files, Dispatchers.IO) }
    private val repository by lazy { ProcessingRepository(database) }
    private val settings by lazy {
        ProcessingSettings(PreferenceDataStoreFactory.create { folder.root.resolve("s.preferences_pb") })
    }
    private val power = MutableStateFlow(Power(isPlugged = false, percent = 80))
    private var installed = setOf(ModelRole.TRANSCRIPTION, ModelRole.DIARIZATION)
    private var chargerWaits = 0
    private val scope = CoroutineScope(Dispatchers.IO + Job())

    private val processing by lazy {
        Processing(
            app, repository, settings,
            object : VerifiedModels {
                override fun observe(role: ModelRole): Flow<VerifiedModel?> =
                    MutableStateFlow(VerifiedModel(File("m"), role.name, "r1", "q8_0", "aaa").takeIf { role in installed })
                override suspend fun find(role: ModelRole) = observe(role).first()
                override fun reportUnusable(role: ModelRole, model: VerifiedModel) = Unit
            },
            object : PowerMonitor {
                override val power: Flow<Power> = this@AutoTranscriptionTest.power
            },
            object : ChargerWait {
                override fun schedule() {
                    chargerWaits++
                }
            },
            LeftBehind(repository, files, SpeechAudioMaker { Long.MAX_VALUE }, scope, Dispatchers.IO),
            ProcessingNotification(app), scope,
        )
    }

    @Before
    fun setUp() {
        database = Room.databaseBuilder<MalgyeolDatabase>(app, folder.root.resolve("test.db").path)
            .setDriver(BundledSQLiteDriver()).build()
    }

    @After
    fun tearDown() = database.close()

    /** 녹음 하나를 끝냈다. 돌려주는 것은 그 녹음의 상태와, 처리 서비스를 시작했는지. */
    private suspend fun record(id: String): Pair<ProcessingStatus, Boolean> {
        recordings.begin(NewRecording(id, "제목", 0, null, 48_000, 1))
        processing.onRecorded(id)
        scope.coroutineContext.job.children.forEach { it.join() }
        return repository.observeStatus(id).first() to (shadowOf(app).nextStartedService != null)
    }

    private fun waitsForCharger(status: ProcessingStatus) = status is ProcessingStatus.Paused && status.reason == PauseReason.CHARGER

    @Test
    fun `고르기 전에는 저절로 전사하지 않는다`() = runBlocking<Unit> {
        assertThat(record("a")).isEqualTo(ProcessingStatus.None to false)
        assertThat(chargerWaits).isEqualTo(0)
    }

    @Test
    fun `항상으로 두면 바로 시작하고 배터리가 적으면 충전기를 기다린다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        val (status, isStarted) = record("a")
        assertThat(status).isInstanceOf(ProcessingStatus.Queued::class.java)
        assertThat(isStarted).isTrue()
        repository.cancel("a", 0)

        power.value = Power(isPlugged = false, percent = 20)
        val (held, isStartedWhileLow) = record("b")
        assertThat(waitsForCharger(held)).isTrue()
        assertThat(isStartedWhileLow).isFalse()
        assertThat(chargerWaits).isEqualTo(1)
    }

    @Test
    fun `충전할 때로 두면 충전기를 꽂고 있어도 시스템의 작업에 맡긴다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.CHARGING)
        power.value = Power(isPlugged = true, percent = 100)
        val (status, isStarted) = record("a")
        assertThat(waitsForCharger(status)).isTrue()
        assertThat(isStarted).isFalse()
        assertThat(chargerWaits).isEqualTo(1)
    }

    @Test
    fun `전사 모델이 없으면 실패를 쌓지 않고, 화자 모델만 없으면 글이라도 옮긴다`() = runBlocking<Unit> {
        settings.setAutoTranscription(AutoTranscription.ALWAYS)
        installed = setOf(ModelRole.DIARIZATION)
        assertThat(record("a").first).isEqualTo(ProcessingStatus.None)
        installed = setOf(ModelRole.TRANSCRIPTION)
        assertThat(record("b").first).isInstanceOf(ProcessingStatus.Queued::class.java)
        // 그 사이 모델을 설치하면 화자까지 나눈다.
        assertThat(repository.hasDiarization("b")).isTrue()
    }

    @Test
    fun `직접 시작할 때도 설정의 언어와 화자 나누기를 쓴다`() = runBlocking<Unit> {
        settings.setDefaults(TranscriptDefaults(SpokenLanguage.ENGLISH, TranscriptStyle.VERBATIM, hasSpeakers = false))
        recordings.begin(NewRecording("a", "제목", 0, null, 48_000, 1))
        processing.start("a", StartChoice(TranscriptStyle.CLEAN, usesWords = false))
        scope.coroutineContext.job.children.forEach { it.join() }
        val run = checkNotNull(repository.next())
        assertThat(run.language).isEqualTo("en")
        assertThat(run.style).isEqualTo(TranscriptStyle.CLEAN)
        assertThat(repository.hasDiarization("a")).isFalse()
    }

    @Test
    fun `알림은 개수만 말한다`() {
        val (title, body) = settledText(mapOf(Settled.DONE to 2, Settled.WAITS_FOR_CHARGER to 1), app.resources)
        assertThat(title).isEqualTo(R.string.processing_done)
        assertThat(body).isEqualTo("녹음 2개를 글로 옮겼어요.\n녹음 1개는 충전기를 꽂으면 이어서 할게요.")
        assertThat(settledText(mapOf(Settled.FAILED to 1), app.resources).first).isEqualTo(R.string.processing_failed)
        assertThat(settledText(mapOf(Settled.DONE_WITHOUT_SPEAKERS to 1), app.resources))
            .isEqualTo(R.string.processing_done to "녹음 1개는 글만 옮겼어요. 화자 나누기 모델이 없어 화자는 나누지 못했어요.")
    }

    @Test
    fun `충전기를 기다리던 녹음이 끝나면 끝난 것만 알리고, 앱을 열면 거둔다`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val screen = ComponentName(app, "Main")
        shadowOf(app.packageManager).run {
            addActivityIfNotPresent(screen)
            addIntentFilterForActivity(screen, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        }
        // 앱의 화면이 뒤로 갔다.
        val background = RunningAppProcessInfo(app.packageName, Process.myPid(), null).apply { importance = IMPORTANCE_SERVICE }
        shadowOf(app.getSystemService(ActivityManager::class.java)).setProcesses(listOf(background))
        val shown = shadowOf(app.getSystemService(NotificationManager::class.java))
        val notifications = ProcessingNotification(app)
        notifications.showSettled("a", Settled.WAITS_FOR_CHARGER)
        notifications.showSettled("a", Settled.DONE)
        assertThat(shown.allNotifications.single().extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            .isEqualTo("녹음 1개를 글로 옮겼어요.")
        notifications.clearSettled()
        assertThat(shown.allNotifications).isEmpty()
    }
}
