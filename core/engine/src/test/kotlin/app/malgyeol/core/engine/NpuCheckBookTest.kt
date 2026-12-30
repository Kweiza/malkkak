package app.malgyeol.core.engine

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.malgyeol.core.common.Edits
import app.malgyeol.core.common.SettingsFile
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.NpuCheck
import app.malgyeol.core.inference.VerifiedModel
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 확인을 언제 시키고 무엇을 적어 두는지. 확인 자체는 `native/npu/tests/test_check.cpp` 가 시험한다. */
class NpuCheckBookTest {
    @get:Rule val folder = TemporaryFolder()

    private val file by lazy { SettingsFile(PreferenceDataStoreFactory.create { folder.root.resolve("npu.preferences_pb") }, PlainEdits) }
    private var now = 1_000_000_000_000L
    private val book by lazy { NpuCheckBook(file, "시스템 1") { now } }
    private lateinit var model: VerifiedModel

    @Before
    fun install() {
        val home = folder.newFolder("w8")
        home.resolve("part0").writeText("조각")
        model = VerifiedModel(home, "npu", "r1", "w8", "ccc")
    }

    private val right = NpuCheck(true, "encoded 0.0085")
    private val wrong = NpuCheck(false, "encoded 1.2")

    /** 전사 한 번. [answer] 가 null 이면 확인하다가 [failure] 로 끝난다. @return 확인을 시켰는가. */
    private fun transcribe(answer: NpuCheck?, failure: EngineFailure = EngineFailure.NPU_FAILED, on: NpuCheckBook = book): Boolean = runBlocking {
        var isAsked = false
        on.checked(model) { onChecked ->
            isAsked = onChecked != null
            engine(onChecked, answer, failure)
        }.toList()
        isAsked
    }

    private fun engine(onChecked: ((NpuCheck) -> Unit)?, answer: NpuCheck?, failure: EngineFailure): Flow<String> = flow {
        if (onChecked != null) {
            if (answer == null) throw EngineException(failure, "열지 못했다")
            thread { onChecked(answer) }.join() // Binder 스레드에서 온다
            if (!answer.isRight) throw EngineException(EngineFailure.NPU_FAILED, "틀린 답")
        }
        emit("글")
    }

    private fun known(on: NpuCheckBook = book) = runBlocking { on.observe(model).first() }

    private fun failing(answer: NpuCheck?, failure: EngineFailure = EngineFailure.NPU_FAILED) =
        assertThrows(EngineException::class.java) { transcribe(answer, failure) }

    @Test
    fun `맞는 답을 내면 한 번만 확인한다`() {
        assertThat(known()).isNull()
        assertThat(transcribe(right)).isTrue()
        assertThat(known()).isEqualTo(right)
        assertThat(runBlocking { book.latest.first() }).isEqualTo(right)
        assertThat(transcribe(null)).isFalse()
    }

    @Test
    fun `틀린 답을 한 번 내면 다시는 열지 않고 까닭을 남긴다`() {
        failing(wrong)
        assertThat(known()).isEqualTo(wrong)
        val refused = assertThrows(EngineException::class.java) { runBlocking { book.checked<String>(model) { error("열면 안 된다") }.toList() } }
        assertThat(refused.failure).isEqualTo(EngineFailure.NPU_FAILED)
        assertThat(refused.detail).isEqualTo(wrong.detail)
    }

    @Test
    fun `답을 보지 못한 것은 두 번까지 해 보고 그만둔다`() {
        failing(null, EngineFailure.ENGINE_DIED)
        assertThat(known()).isNull()
        failing(null)
        assertThat(known()).isEqualTo(NpuCheck(false, "열지 못했다"))
    }

    @Test
    fun `답을 보지 못해 그만둔 것은 하루 뒤에 한 번씩 다시 해 보고, 틀린 답은 그대로 둔다`() {
        repeat(2) { failing(null) }
        now += 23.hours.inWholeMilliseconds
        assertThat(known()?.isRight).isFalse()
        now += 1.hours.inWholeMilliseconds
        assertThat(known()).isNull()
        failing(null)
        assertThat(known()?.isRight).isFalse()
        // 시계를 이틀 뒤로 돌렸다.
        now -= 48.hours.inWholeMilliseconds
        failing(wrong)
        now += 1_000.hours.inWholeMilliseconds
        assertThat(known()).isEqualTo(wrong)
    }

    @Test
    fun `한 번 못 보았어도 다음에 맞으면 맞은 것이다`() {
        failing(null)
        assertThat(transcribe(right)).isTrue()
        assertThat(known()).isEqualTo(right)
    }

    @Test
    fun `맞은 뒤의 실패는 확인과 상관없다`() {
        transcribe(right)
        repeat(3) {
            assertThrows(EngineException::class.java) {
                runBlocking { book.checked<String>(model) { flow { throw EngineException(EngineFailure.NPU_FAILED, "도중에") } }.toList() }
            }
        }
        assertThat(known()).isEqualTo(right)
    }

    /** 확인을 시작한 채 돌아오지 않는 전사. */
    private suspend fun CoroutineScope.hangingCheck(): Job {
        val isStarted = CompletableDeferred<Unit>()
        val job = launch { book.checked<String>(model) { flow { isStarted.complete(Unit); awaitCancellation() } }.collect {} }
        isStarted.await()
        return job
    }

    @Test
    fun `확인하는 동안 그만두게 한 것은 세지 않는다`() = runBlocking<Unit> {
        repeat(3) {
            hangingCheck().cancelAndJoin()
        }
        assertThat(book.observe(model).first()).isNull()
        assertThat(transcribe(right)).isTrue()
    }

    @Test
    fun `확인하다가 앱까지 두 번 죽으면 그만둔다`() = runBlocking<Unit> {
        // 앱이 죽으면 아무것도 끝맺지 못하고 적은 것만 남는다.
        repeat(2) {
            val job = hangingCheck()
            val left = file.data.first().toPreferences()
            job.cancelAndJoin()
            file.note { it.clear(); it += left }
        }
        val refused = assertThrows(EngineException::class.java) { runBlocking { book.checked<String>(model) { error("열면 안 된다") }.toList() } }
        assertThat(refused.detail).isEqualTo("확인하다가 앱이 멈췄다")
    }

    @Test
    fun `시스템이나 앱, 모델 파일이 바뀌면 다시 확인한다`() {
        failing(wrong)
        val updated = NpuCheckBook(file, "시스템 2")
        assertThat(known(on = updated)).isNull()
        assertThat(runBlocking { updated.latest.first() }).isNull()
        assertThat(transcribe(right, on = updated)).isTrue()
        assertThat(known(on = updated)).isEqualTo(right)

        // 상한 파일을 다시 받은 것. 해시는 같다.
        val part: File = model.file.resolve("part0")
        part.setLastModified(part.lastModified() + 60_000)
        assertThat(known(on = updated)).isNull()
        model = model.copy(sha256 = "ddd")
        assertThat(known(on = updated)).isNull()
        // 그사이에 지웠다.
        model.file.deleteRecursively()
        assertThat(known(on = updated)).isNull()
    }

    private object PlainEdits : Edits {
        override fun launch(edit: suspend () -> Unit) = runBlocking { edit() }
        override suspend fun <T : Any> run(edit: suspend () -> T): T = edit()
        override suspend fun <T : Any> quietly(edit: suspend () -> T): T = edit()
    }
}
