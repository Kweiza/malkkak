package app.malgyeol.core.database

import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.inference.Attribution
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.RecognizedWord
import app.malgyeol.core.inference.SpokenUtterance
import app.malgyeol.core.inference.TranscriptPiece
import app.malgyeol.core.inference.WordChange
import app.malgyeol.core.inference.WordSpeaker
import java.io.File
import kotlinx.coroutines.Dispatchers

internal val CPU = Placement(ComputeDevice.CPU, 0.0)

/** 누가 한 말인가. [slot] 이 null 이면 화자를 정하지 못했다. */
internal data class Said(val slot: Int?, val text: String)

/** 확실하고 겹치지 않은 단어. */
internal fun plainSpeaker(slot: Int?) = WordSpeaker(slot, 0.9f, isUncertain = false, isOverlapped = false, otherSlot = null)

/** 녹음 행을 만들고 전사까지 끝낸다. 단어는 1초마다 하나씩이고 [recovered] 번째는 다시 들어 되찾은 것이다. 화자는 아직 나누지 않았다. */
internal suspend fun MalgyeolDatabase.saveText(id: String, lines: List<Said>, title: String = id, options: TranscriptOptions = TranscriptOptions(), changes: List<Heard> = emptyList(), recovered: Set<Int> = emptySet()) {
    RecordingRepository(this, ProcessSession("시험"), RecordingFiles(File("없음")), Dispatchers.IO)
        .begin(NewRecording(id, title, 0, null, 48_000, 1))
    val processing = ProcessingRepository(this)
    val words = lines.flatMap { it.text.split(' ') }.mapIndexed { i, text -> RecognizedWord(text, i * 1_000L, i * 1_000L + 800, i in recovered) }
    processing.enqueue(id, options, now = 0)
    val run = checkNotNull(processing().run(id, RunStage.TRANSCRIBE))
    processing.savePieces(run.id, listOf(pieceOf(words, changes)), 160_000, CPU, now = 1)
    if (options.hasSpeakers) processing.finishTranscription(run.id, now = 2)
    else processing.finishDiarization(run, attributionOf(lines), now = 2)
}

/** [saveText] 에 이어 화자까지 나눈다. */
internal suspend fun MalgyeolDatabase.saveTranscript(
    id: String,
    lines: List<Said>,
    title: String = id,
    changes: List<Heard> = emptyList(),
    recovered: Set<Int> = emptySet(),
    speakerOf: (word: Int, slot: Int?) -> WordSpeaker = { _, slot -> plainSpeaker(slot) },
) {
    saveText(id, lines, title, changes = changes, recovered = recovered)
    val processing = ProcessingRepository(this)
    processing.finishDiarization(checkNotNull(processing().run(id, RunStage.DIARIZE)), attributionOf(lines, speakerOf), now = 3)
}

/** [first] 번째 단어부터 [count] 개는 원래 [original] 로 들린 것을 [word] 로 바꿔 적은 것이다. */
internal data class Heard(val first: Int, val count: Int, val word: String, val original: String)

private fun pieceOf(words: List<RecognizedWord>, changes: List<Heard>) = TranscriptPiece(
    0, 160_000, words.joinToString(" ") { it.text }, words,
    changes = changes.map { (first, count, word, original) ->
        val start = words.take(first).sumOf { it.text.length + 1 }
        val length = words.subList(first, first + count).sumOf { it.text.length + 1 } - 1
        WordChange(word, original, start, start + length, first, count, scoreGap = -3f)
    },
)

internal fun attributionOf(
    lines: List<Said>,
    speakerOf: (word: Int, slot: Int?) -> WordSpeaker = { _, slot -> plainSpeaker(slot) },
): Attribution {
    var from = 0
    val utterances = lines.map { (slot, text) ->
        val count = text.split(' ').size
        SpokenUtterance(slot, from, count, 0, 0, from * 1_000L, (from + count - 1) * 1_000L + 800).also { from += count }
    }
    val slots = lines.flatMap { line -> line.text.split(' ').map { line.slot } }
    return Attribution(slots.mapIndexed(speakerOf), utterances)
}
