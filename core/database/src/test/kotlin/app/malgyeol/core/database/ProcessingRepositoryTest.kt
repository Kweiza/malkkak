package app.malgyeol.core.database

import androidx.room3.Room
import androidx.sqlite.SQLiteException
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.dao.PieceRows
import app.malgyeol.core.database.entity.ModelStamp
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.entity.TranscriptPieceEntity
import app.malgyeol.core.database.entity.WordEntity
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.RunState
import app.malgyeol.core.database.model.SpeakerPick
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.database.model.WordTimeSource
import app.malgyeol.core.inference.Attribution
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.EngineReport
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.RecognizedWord
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.SpeakerActivity
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.SpokenUtterance
import app.malgyeol.core.inference.TranscriptPiece
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.WordSpeaker
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProcessingRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MalgyeolDatabase
    private lateinit var recordings: RecordingRepository
    private lateinit var processing: ProcessingRepository
    private lateinit var transcripts: TranscriptRepository

    @Before
    fun setUp() {
        database = Room.databaseBuilder<MalgyeolDatabase>(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
            .configured(Dispatchers.IO)
            .build()
        recordings = RecordingRepository(database, ProcessSession("시험"), RecordingFiles(folder.root), Dispatchers.IO)
        processing = ProcessingRepository(database)
        transcripts = TranscriptRepository(database)
    }

    @After
    fun tearDown() = database.close()

    private val audio = SpeechAudio(File("없음"), totalSamples = 1_600_000)

    private suspend fun enqueue(id: String): ProcessingRunEntity {
        recordings.begin(NewRecording(id, id, 0, null, 48_000, 1))
        recordings.finishOrDiscard(id, frames = 48_000, durationMillis = 1_000, sizeBytes = 1)
        processing.enqueue(id, TranscriptOptions(), now = 0)
        return processing.next()!!
    }

    private suspend fun begin(run: ProcessingRunEntity) = processing.begin(run.id, audio, now = 1)

    private fun piece(begin: Long, vararg words: RecognizedWord, text: String = words.joinToString(" ") { it.text }) =
        TranscriptPiece(begin, begin + 16_000, text, words.toList())

    private suspend fun save(run: ProcessingRunEntity, vararg pieces: TranscriptPiece, now: Long) =
        processing.savePieces(run.id, pieces.toList(), pieces.last().endSample, CPU, now)

    private fun word(text: String, start: Long) = RecognizedWord(text, start, start + 300)

    private suspend fun status(id: String) = processing.observeStatus(id).first()

    // ---- 대기열 ----

    @Test
    fun `녹음하면서 미리 하는 것은 이을지 정하기 전에는 차례가 오지 않고, 이으면 저장한 자리부터 나온다`() = runTest {
        recordings.begin(NewRecording("a", "a", 0, null, 48_000, 1))
        processing.startWhileRecording("a", TranscriptOptions(), now = 0)
        assertThat(enqueue("b").recordingId).isEqualTo("b")
        val early = checkNotNull(processing.run("a", RunStage.TRANSCRIBE))
        save(early, piece(0, word("가", 0)), now = 2)
        processing.requeueLeftBehind(now = 3) // 앱이 죽었다 켜졌다
        assertThat(processing.next()!!.recordingId).isEqualTo("b")
        assertThat(processing.undecided()).isEmpty() // 아직 녹음하는 중이거나 되살리지 못했다

        recordings.finishOrDiscard("a", frames = 48_000, durationMillis = 1_000, sizeBytes = 1)
        assertThat(processing.undecided()).containsExactly("a")
        // 끝난 뒤에 온 미리 하기는 있던 것을 건드리지 않는다.
        processing.startWhileRecording("a", TranscriptOptions(hasSpeakers = false), now = 4)
        assertThat(processing.hasDiarization("a")).isTrue()
        assertThat(processing.next()!!.recordingId).isEqualTo("b")
        processing.resume("a", now = 5)
        assertThat(processing.next()!!.run { recordingId to processedSamples }).isEqualTo("a" to 16_000L)
        assertThat(processing.undecided()).isEmpty()
    }

    @Test
    fun `모델을 기다리는 것은 앱이 죽어도 차례가 오지 않고, 그만두면 청하지 않은 때로 돌아간다`() = runTest {
        for (id in listOf("나", "가")) {
            recordings.begin(NewRecording(id, id, 0, null, 48_000, 1))
            recordings.finishOrDiscard(id, frames = 48_000, durationMillis = 1_000, sizeBytes = 1)
            processing.enqueue(id, TranscriptOptions(), now = 1, holdFor = PauseReason.MODEL)
        }
        processing.requeueLeftBehind(now = 2)
        processing.requeueTimeLimited(now = 2)
        assertThat(processing.next()).isNull()
        assertThat(processing.undecided()).containsExactly("나", "가").inOrder()

        processing.cancel("나", now = 3)
        assertThat(processing.observeStatus("나").first()).isEqualTo(ProcessingStatus.None)
        assertThat(processing.run("나", RunStage.DIARIZE)).isNull()
        processing.resume("가", now = 4)
        assertThat(processing.undecided()).isEmpty()
        assertThat(checkNotNull(processing.next()).recordingId).isEqualTo("가")
        processing.cancel("가", now = 5) // 줄에 섰던 것은 멈춘 것으로 남는다
        assertThat(processing.observeStatus("가").first()).isEqualTo(ProcessingStatus.Cancelled(RunStage.TRANSCRIBE, 0f))
    }

    @Test
    fun `앞 단계가 끝나야 다음 단계의 차례가 온다`() = runTest {
        val transcribe = enqueue("a")
        assertThat(transcribe.stage).isEqualTo(RunStage.TRANSCRIBE)
        assertThat(begin(transcribe)).isTrue()
        assertThat(processing.next()).isNull()

        processing.finishTranscription(transcribe.id, now = 2)
        assertThat(processing.next()!!.stage).isEqualTo(RunStage.DIARIZE)

        processing.enqueue("a", TranscriptOptions(), now = 3)
        processing.fail(processing.next()!!.id, EngineException(EngineFailure.MODEL_MISSING, "시험"), now = 4)
        assertThat(processing.next()).isNull()
        assertThat(status("a")).isEqualTo(ProcessingStatus.Failed(RunStage.TRANSCRIBE, 0f, EngineFailure.MODEL_MISSING))
    }

    @Test
    fun `취소하면 자리가 남고 이어서 하면 거기서 시작한다`() = runTest {
        val run = enqueue("a")
        begin(run)
        save(run, piece(0, word("하나", 0)), now = 2)
        processing.cancel("a", now = 3)
        assertThat(status("a")).isEqualTo(ProcessingStatus.Cancelled(RunStage.TRANSCRIBE, 0.01f))
        assertThat(processing.next()).isNull()
        // 늦게 닿은 실패가 취소를 덮어쓰지 않는다.
        processing.fail(run.id, EngineException(EngineFailure.INTERNAL, "늦음"), now = 4)
        assertThat(status("a")).isInstanceOf(ProcessingStatus.Cancelled::class.java)

        processing.resume("a", now = 5)
        val again = processing.next()!!
        assertThat(again.id).isEqualTo(run.id)
        assertThat(processing.resumePoint(again).nextSample).isEqualTo(16_000)
    }

    @Test
    fun `죽은 프로세스가 남긴 것을 잇되 헛돌기만 하면 멈춰 둔다`() = runTest {
        val run = enqueue("a")
        repeat(2) {
            begin(processing.next()!!)
            processing.requeueLeftBehind(now = 1)
            assertThat(status("a")).isEqualTo(ProcessingStatus.Queued(RunStage.TRANSCRIBE, 0f))
        }
        begin(processing.next()!!)
        processing.requeueLeftBehind(now = 2)
        assertThat(status("a")).isEqualTo(ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0f, PauseReason.INTERRUPTED))

        // 한 조각이라도 저장했으면 헛돈 것이 아니다.
        processing.resume("a", now = 3)
        begin(processing.next()!!)
        save(run, piece(0, word("하나", 0)), now = 4)
        assertThat(processing.observeRun(run.id).first()!!.idleStarts).isEqualTo(0)
    }

    @Test
    fun `멈추라고 해서 멈춘 것은 앱이 죽은 횟수로 세지 않는다`() = runTest {
        val run = enqueue("a")
        repeat(5) {
            assertThat(begin(processing.next()!!)).isTrue()
            if (it % 2 == 0) processing.pause(run.id, PauseReason.RECORDING, now = 1) // 녹음을 기다리다 멈췄다
            processing.requeueStopped(now = 1)
            assertThat(status("a")).isEqualTo(ProcessingStatus.Queued(RunStage.TRANSCRIBE, 0f))
        }
        begin(processing.next()!!)
        processing.requeueLeftBehind(now = 2) // 이번에는 앱이 죽었다. 처음이다
        assertThat(status("a")).isEqualTo(ProcessingStatus.Queued(RunStage.TRANSCRIBE, 0f))

        processing.enqueue("a", TranscriptOptions(), now = 3, holdFor = PauseReason.CHARGER)
        processing.requeueStopped(now = 4)
        assertThat(status("a")).isEqualTo(ProcessingStatus.Paused(RunStage.TRANSCRIBE, 0f, PauseReason.CHARGER))
    }

    @Test
    fun `시간이 다 되어 멈춘 것은 앱을 열면 다시 줄을 선다`() = runTest {
        begin(enqueue("a"))
        processing.pauseAll(PauseReason.TIME_LIMIT, now = 1)
        assertThat(processing.next()).isNull()
        processing.requeueTimeLimited(now = 2)
        assertThat(processing.next()).isNotNull()
    }

    // ---- 결과 ----

    @Test
    fun `조각의 결과와 이어 갈 자리는 함께 남거나 함께 없다`() = runTest {
        val run = enqueue("a")
        begin(run)
        val dao = database.processing()
        save(run, piece(0, word("안녕하세요", 0), word("여러분", 400)), now = 2)
        // 저장하는 도중에 실패하도록 없는 처리의 단어를 섞는다.
        val broken = WordEntity(run.id + 99, 0, 0, 0, 1, "섞임", WordTimeSource.ALIGNER)
        val thrown = runCatching {
            val rows = PieceRows(TranscriptPieceEntity(run.id, 0, 16_000, 32_000, "오늘은", isFailed = false), listOf(broken), emptyList())
            dao.commitPieces(run.id, listOf(rows), nextSample = 32_000, CPU, now = 3)
        }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(SQLiteException::class.java)

        assertThat(processing.words("a").map { it.text }).containsExactly("안녕하세요", "여러분").inOrder()
        assertThat(processing.observeRun(run.id).first()!!.processedSamples).isEqualTo(16_000)
        assertThat(transcripts.observe("a").first().lines).hasSize(1)
    }

    @Test
    fun `화자 확률과 엔진 상태가 값 그대로 돌아오고 끝나면 상태만 지운다`() = runTest {
        processing.finishTranscription(enqueue("a").id, now = 1)
        val run = processing.next()!!
        begin(run)
        val parts = List(3) { part -> SpeakerActivity(part * 2L, 10_000, 8, FloatArray(16) { (part * 16 + it) / 64f }) }
        parts.forEachIndexed { i, it -> processing.saveActivity(run.id, it, ResumePoint((i + 1) * 320L, byteArrayOf(i.toByte())), CPU, now = 2) }

        val resumed = processing.resumePoint(processing.observeRun(run.id).first()!!)
        assertThat(resumed.nextSample).isEqualTo(960)
        assertThat(resumed.engineState).isEqualTo(byteArrayOf(2))
        val read = processing.activity(run.id).toList()
        assertThat(read.map { it.firstFrame }).containsExactly(0L, 2L, 4L).inOrder()
        assertThat(read.map { it.probabilities.toList() }).isEqualTo(parts.map { it.probabilities.toList() })

        processing.finishDiarization(run, Attribution(emptyList(), emptyList()), now = 3)
        assertThat(database.processing().engineState(run.id)).isNull()
        assertThat(processing.activity(run.id).toList()).hasSize(3)
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
    }

    /** 첫 조각, 그리고 다시 풀어 세 토막이 된 조각: 시각을 못 맞춘 토막, 단어가 있는 토막, 전사하지 못한 토막. */
    private suspend fun transcribed(): ProcessingRunEntity {
        val transcribe = enqueue("a")
        begin(transcribe)
        save(transcribe, piece(0, word("시작할까요", 0), word("네", 500)), now = 2)
        save(
            transcribe,
            piece(16_000, text = " 시각을 모르는 글 "),
            piece(32_000, word("그럼", 2_000), word("먼저", 2_400)),
            piece(48_000, text = "").copy(isFailed = true),
            now = 3,
        )
        assertThat(processing.observeRun(transcribe.id).first()!!.processedSamples).isEqualTo(64_000)
        processing.finishTranscription(transcribe.id, now = 5)
        return processing.next()!!
    }

    @Test
    fun `화자를 나누기 전에는 받아 적은 구간 그대로 보인다`() = runTest {
        transcribed()
        val transcript = transcripts.observe("a").first()
        assertThat(transcript.speakers).isEmpty()
        assertThat(transcript.lines.map { it.text }).containsExactly("시작할까요 네", "시각을 모르는 글", "그럼 먼저", "").inOrder()
        assertThat(transcript.lines.map { it.speaker }.toSet()).containsExactly(LineSpeaker.Pending)
        assertThat(transcript.lines.map { it.startMillis }).containsExactly(0L, 1_000L, 2_000L, 3_000L).inOrder()
        assertThat(transcript.lines.map { it.words.size }).containsExactly(2, 0, 2, 0).inOrder()
        assertThat(transcript.lines.map { it.isFailed }).containsExactly(false, false, false, true).inOrder()
    }

    private val attribution = Attribution(
        words = listOf(
            WordSpeaker(3, 0.98f, isUncertain = false, isOverlapped = false, otherSlot = null),
            WordSpeaker(0, 0.4f, isUncertain = true, isOverlapped = true, otherSlot = 3),
            WordSpeaker(3, 0.9f, isUncertain = false, isOverlapped = false, otherSlot = null),
            WordSpeaker(3, 0.45f, isUncertain = true, isOverlapped = false, otherSlot = null),
        ),
        utterances = listOf(
            SpokenUtterance(3, 0, 1, 0, 0, 0, 300),
            SpokenUtterance(0, 1, 1, 1, 1, 500, 800),
            SpokenUtterance(3, 2, 2, 1, 0, 2_000, 2_700),
        ),
    )

    @Test
    fun `불확실한 화자를 확정된 화자로 보여 주지 않는다`() = runTest {
        processing.finishDiarization(transcribed(), attribution, now = 6)
        val transcript = transcripts.observe("a").first()
        val (first, second) = transcript.speakers
        assertThat(transcript.speakers.map { it.number }).containsExactly(1, 2).inOrder()

        assertThat(transcript.lines.map { it.text })
            .containsExactly("시작할까요", "네", "시각을 모르는 글", "그럼 먼저", "").inOrder()
        assertThat(transcript.lines.map { it.speaker }).containsExactly(
            LineSpeaker.Known(second), LineSpeaker.Likely(first), LineSpeaker.Unknown, LineSpeaker.Known(second), LineSpeaker.Unknown,
        ).inOrder()
        // 확실한 줄 안에서도 불확실한 단어는 따로 표시된다.
        assertThat(transcript.lines[3].words.map { it.isSpeakerUncertain }).containsExactly(false, true).inOrder()
        assertThat(transcript.lines[1].words.single().isOverlapped).isTrue()
    }

    @Test
    fun `전사하지 못한 구간은 자리를 남기고 사람이 적어 넣을 수 있다`() = runTest {
        processing.finishDiarization(transcribed(), attribution, now = 6)
        val failed = transcripts.observe("a").first().lines.single { it.isFailed }
        assertThat(failed.startMillis to failed.endMillis).isEqualTo(3_000L to 4_000L)
        TranscriptEditor(database).setText(failed.id, "들어 보니 이 말", now = 7)
        val written = transcripts.observe("a").first().lines.single { it.id == failed.id }
        assertThat(written.isFailed to written.text).isEqualTo(false to "들어 보니 이 말")
    }

    @Test
    fun `다시 전사하거나 녹음을 지우면 앞의 결과가 모두 지워진다`() = runTest {
        processing.finishDiarization(transcribed(), attribution, now = 6)
        processing.enqueue("a", TranscriptOptions(), now = 7)
        assertThat(transcripts.observe("a").first().lines).isEmpty()
        assertThat(transcripts.observe("a").first().speakers).isEmpty()

        recordings.delete("a")
        assertThat(status("a")).isEqualTo(ProcessingStatus.None)
        assertThat(processing.next()).isNull()
    }

    @Test
    fun `화자 모델이 없어 건너뛰면 글만 남고 나중에 화자만 나눌 수 있다`() = runTest {
        val run = transcribed()
        val nobody = attribution.copy(words = List(4) { plainSpeaker(null) }, utterances = attribution.utterances.map { it.copy(slot = null) })
        processing.skipDiarization(run, nobody, now = 6)
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done(isMissingSpeakers = true))
        assertThat(processing.next()).isNull()
        val texts = listOf("시작할까요", "네", "시각을 모르는 글", "그럼 먼저", "")
        val plain = transcripts.observe("a").first()
        assertThat(plain.lines.map { it.text }).isEqualTo(texts)
        assertThat(plain.lines.map { it.speaker }.toSet()).containsExactly(LineSpeaker.Unknown)
        assertThat(plain.speakers).isEmpty()
        // 줄을 고치고 화자도 붙일 수 있다.
        val editor = TranscriptEditor(database)
        editor.setText(plain.lines[0].id, "고친 글", now = 7)
        editor.setSpeaker(listOf(plain.lines[1].id), SpeakerPick.New, now = 8)
        assertThat(transcripts.observe("a").first().speakers).hasSize(1)

        // 이어서 하기는 건너뛴 것을 건드리지 않는다.
        processing.resume("a", now = 9)
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done(isMissingSpeakers = true))

        // 다 나누기 전에는 그만두든 실패하든 모델이 다시 없어지든 글과 고친 것이 그대로다.
        val edited = transcripts.observe("a").first()
        val edits = transcripts.observeEdits("a").first()
        assertThat(edits).hasSize(2)
        suspend fun begin(): ProcessingRunEntity {
            processing.requeueDiarization("a", now = 10)
            val again = processing.next()!!
            assertThat(again.id to again.stage).isEqualTo(run.id to RunStage.DIARIZE)
            assertThat(processing.begin(again.id, audio, now = 10)).isTrue()
            return again
        }
        suspend fun checkKept() {
            assertThat(transcripts.observe("a").first()).isEqualTo(edited)
            assertThat(transcripts.observeEdits("a").first()).isEqualTo(edits)
        }
        begin()
        checkKept()
        processing.cancel("a", now = 11)
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done(isMissingSpeakers = true))
        checkKept()
        processing.fail(begin().id, EngineException(EngineFailure.ENGINE_DIED, "시험"), now = 11)
        assertThat(status("a")).isInstanceOf(ProcessingStatus.Failed::class.java)
        checkKept()
        processing.skipDiarization(begin(), nobody, now = 11)
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done(isMissingSpeakers = true))
        checkKept()

        processing.finishDiarization(begin(), attribution, now = 11)
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
        assertThat(transcripts.observeEdits("a").first()).isEmpty()
        assertThat(transcripts.observe("a").first().lines.map { it.text }).isEqualTo(texts)
        assertThat(transcripts.observe("a").first().speakers.map { it.number }).containsExactly(1, 2).inOrder()
        // 다 나눈 것은 다시 나누지 않는다.
        processing.requeueDiarization("a", now = 12)
        assertThat(status("a")).isEqualTo(ProcessingStatus.Done())
    }

    @Test
    fun `실제로 돈 장치는 조각과 함께 구간마다 적히고, 단계에는 합쳐 적힌다`() = runTest {
        val run = enqueue("a")
        processing.begin(run.id, audio, now = 1)
        suspend fun saved() = processing.observeRun(run.id).first()!!
        suspend fun pieces() = database.transcripts().pieces("a").map { it.device to it.acceleratorShare }
        assertThat(saved().usedDevice).isNull()

        processing.savePieces(run.id, listOf(piece(0), piece(16_000)), 32_000, Placement(ComputeDevice.GPU, 1.0), now = 2)
        assertThat(saved().usedDevice to saved().acceleratorShare).isEqualTo(ComputeDevice.GPU to 1.0)
        // 앞의 두 배 길이를 GPU 가, 나머지를 CPU 가 했다.
        processing.savePieces(run.id, listOf(piece(32_000)), 48_000, CPU, now = 3)
        assertThat(pieces()).containsExactly(ComputeDevice.GPU to 1.0, ComputeDevice.GPU to 1.0, ComputeDevice.CPU to 0.0).inOrder()
        assertThat(saved().usedDevice).isEqualTo(ComputeDevice.MIXED)
        assertThat(saved().acceleratorShare!!).isWithin(1e-9).of(2.0 / 3)

        // 끝내는 일은 장치를 건드리지 않고, 처음부터 다시 하면 모르는 것으로 돌아간다.
        processing.finishTranscription(run.id, now = 4)
        assertThat(saved().state).isEqualTo(RunState.DONE)
        assertThat(saved().usedDevice).isEqualTo(ComputeDevice.MIXED)
        processing.reset(run.id, now = 5)
        assertThat(saved().usedDevice to saved().acceleratorShare).isEqualTo(null to null)
    }

    @Test
    fun `앞부분을 어디서 계산했는지 모르면 이어서 해도 전체를 단정하지 않는다`() = runTest {
        val run = enqueue("a")
        begin(run)
        processing.savePieces(run.id, listOf(piece(0)), 16_000, Placement(null, null), now = 2)
        processing.savePieces(run.id, listOf(piece(16_000)), 32_000, Placement(ComputeDevice.GPU, 1.0), now = 3)
        val saved = processing.observeRun(run.id).first()!!
        assertThat(saved.usedDevice to saved.acceleratorShare).isEqualTo(null to null)
        assertThat(database.transcripts().pieces("a").map { it.device to it.acceleratorShare })
            .containsExactly(null to null, ComputeDevice.GPU to 1.0).inOrder()

        // 끝의 아주 짧은 조각은 계산할 것이 없다. 앞의 것이 전체다.
        processing.reset(run.id, now = 4)
        processing.savePieces(run.id, listOf(piece(0)), 16_000, CPU, now = 5)
        processing.savePieces(run.id, listOf(piece(16_000)), 16_100, Placement(null, null), now = 6)
        assertThat(processing.observeRun(run.id).first()!!.usedDevice).isEqualTo(ComputeDevice.CPU)
    }

    private val npuModel = VerifiedModel(File("w8"), "asr-npu-w8", "r1", "w8", "ccc")
    private val speechModel = VerifiedModel(File("asr.gguf"), "asr-q8_0", "r2", "q8_0", "aaa")

    private fun opened(npuEncoder: VerifiedModel?) = EngineEvent.Started(EngineReport("q8_0", "가짜", "설정", "CPU"), npuEncoder)

    @Test
    fun `무엇으로 만들었는지는 저장한 조각에서 나오고, 열기만 한 NPU 는 적지 않는다`() = runTest {
        val run = enqueue("a")
        begin(run)
        suspend fun madeWith() = processing.observeMadeWith("a").first()
        processing.setEngine(run.id, speechModel, opened(npuModel), now = 2)
        assertThat(madeWith()).isEmpty() // 아직 아무것도 만들지 않았다

        processing.addNpuFailure(run.id, now = 3)
        processing.setEngine(run.id, speechModel, opened(null), now = 3)
        save(run, piece(0), now = 4)
        assertThat(madeWith().single().millisByDevice).containsExactly(ComputeDevice.CPU, 1_000L)
        assertThat(madeWith().single().npuModel).isNull()

        // 이어서 할 때 NPU 가 되었다. 몫을 모르는 조각이 끼면 전체의 몫도 모른다.
        processing.setEngine(run.id, speechModel, opened(npuModel), now = 5)
        processing.savePieces(run.id, listOf(piece(16_000), piece(32_000)), 48_000, Placement(ComputeDevice.NPU, null), now = 6)
        val made = madeWith().single()
        assertThat(made.stage).isEqualTo(RunStage.TRANSCRIBE)
        assertThat(made.millisByDevice).containsExactly(ComputeDevice.CPU, 1_000L, ComputeDevice.NPU, 2_000L)
        assertThat(made.device).isEqualTo(ComputeDevice.MIXED)
        assertThat(made.npuModel).isEqualTo(ModelStamp("asr-npu-w8", "r1", "ccc"))
        assertThat(made.engine.modelId).isEqualTo("asr-q8_0")
        val saved = processing.observeRun(run.id).first()!!
        assertThat(saved.acceleratorShare).isNull()

        // CPU 로 다시 열어도 앞의 조각을 만든 모델은 남는다. 처음부터 다시 하면 사라진다.
        processing.setEngine(run.id, speechModel, opened(null), now = 7)
        assertThat(madeWith().single().npuModel).isNotNull()
        processing.reset(run.id, now = 8)
        assertThat(madeWith()).isEmpty()
        assertThat(processing.observeRun(run.id).first()!!.npuModel).isNull()
    }

    @Test
    fun `NPU 가 이어서 실패한 횟수는 앱이 죽거나 다시 해도 남고, NPU 가 조각을 만들어야 지워진다`() = runTest {
        val run = enqueue("a")
        begin(run)
        suspend fun failures() = processing.observeRun(run.id).first()!!.npuFailures
        repeat(2) { processing.addNpuFailure(run.id, now = 2) }
        save(run, piece(0), now = 3) // CPU 가 만든 조각
        processing.requeueLeftBehind(now = 4)
        begin(run)
        processing.fail(run.id, EngineException(EngineFailure.ENGINE_DIED, "시험"), now = 5)
        processing.resume("a", now = 6)
        assertThat(failures()).isEqualTo(2)
        processing.savePieces(run.id, listOf(piece(16_000)), 32_000, Placement(ComputeDevice.NPU, null), now = 7)
        assertThat(failures()).isEqualTo(0)
        processing.addNpuFailure(run.id, now = 8)
        processing.enqueue("a", TranscriptOptions(), now = 9) // 처음부터 다시 전사
        assertThat(processing.next()!!.npuFailures).isEqualTo(0)
    }
}
