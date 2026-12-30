package app.malgyeol.e2e

import app.malgyeol.core.database.schemaStatements
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 심을 전사의 한 줄. */
sealed interface SeedLine

/** 말한 줄. 낱말마다 시작한 때(ms)를 적고, 모두 [WORD_MILLIS] 동안 말한 것으로 친다. */
class Spoken(val slot: Int, vararg val words: Pair<Int, String>, val isUncertain: Boolean = false) : SeedLine {
    val startMillis = words.first().first
    val endMillis = words.last().first + WORD_MILLIS
    val text = words.joinToString(" ") { it.second }

    companion object {
        const val WORD_MILLIS = 400
    }
}

/** 받아 적을 때 자주 쓰는 단어 [term] 으로 바꿔 적은 낱말. [line] 과 [word] 는 줄과, 그 줄 안에서의 순번이다(0 부터). */
class Reworded(val line: Int, val word: Int, val term: String, val heard: String)

/** 전사하지 못한 구간. */
class Unheard(val startMillis: Int, val endMillis: Int) : SeedLine

/**
 * 엔진을 돌리지 않고, 전사와 화자 분리가 끝난 것과 같은 행을 녹음 [recording] 에 넣는 SQL.
 *
 * 줄의 번호는 1 부터 차례대로, 화자의 번호는 칸([Spoken.slot]) 더하기 1 이다. 버전 3 부터는 줄마다 원문도 적는다.
 */
fun transcriptStatements(
    recording: String,
    lines: List<SeedLine>,
    version: Int = LATEST,
    names: Map<Int, String> = emptyMap(),
    changes: List<Reworded> = emptyList(),
): List<String> = buildList {
    add(
        "INSERT INTO processing_runs (id, recording_id, stage, state, processed_samples, total_samples, idle_starts, created_at, updated_at) " +
            "VALUES (1, '$recording', 'TRANSCRIBE', 'DONE', 1, 1, 0, 0, 0), (2, '$recording', 'DIARIZE', 'DONE', 1, 1, 0, 0, 0)",
    )
    for (slot in lines.filterIsInstance<Spoken>().map { it.slot }.distinct().sorted()) {
        add("INSERT INTO speakers (id, run_id, slot, name) VALUES (${slot + 1}, 2, $slot, ${names[slot].quoted()})")
    }
    var word = 0
    lines.forEachIndexed { piece, line ->
        val hasOriginal = version >= 3
        val columns = "INSERT INTO utterances (id, run_id, first_word, last_word, piece, start_ms, end_ms, speaker_id" +
            (if (hasOriginal) ", original_text" else "") + ") VALUES (${piece + 1}, 1"
        when (line) {
            is Unheard -> {
                add(pieceOf(piece, line.startMillis, line.endMillis, "", isFailed = true))
                add("$columns, NULL, NULL, $piece, ${line.startMillis}, ${line.endMillis}, NULL${if (hasOriginal) ", ''" else ""})")
            }
            is Spoken -> {
                add(pieceOf(piece, line.startMillis, line.endMillis, line.text, isFailed = false))
                val first = word
                for ((start, text) in line.words) {
                    add("INSERT INTO words (run_id, ordinal, piece, start_ms, end_ms, text, time_source) VALUES (1, $word, $piece, $start, ${start + Spoken.WORD_MILLIS}, ${text.quoted()}, 'ALIGNER')")
                    add("INSERT INTO word_speakers VALUES (1, $word, ${line.slot + 1}, 0.9, ${if (line.isUncertain) 1 else 0}, 0, NULL)")
                    word++
                }
                add("$columns, $first, ${word - 1}, NULL, ${line.startMillis}, ${line.endMillis}, ${line.slot + 1}${if (hasOriginal) ", ${line.text.quoted()}" else ""})")
            }
        }
    }
    changes.forEachIndexed { i, change ->
        val line = lines[change.line] as Spoken
        val start = line.words.take(change.word).sumOf { it.second.length + 1 }
        val word = lines.take(change.line).filterIsInstance<Spoken>().sumOf { it.words.size } + change.word
        add(
            "INSERT INTO word_changes VALUES (1, $i, ${change.line}, $start, ${start + line.words[change.word].second.length}, " +
                "$word, $word, ${change.term.quoted()}, ${change.heard.quoted()}, 1.0)",
        )
    }
}

private fun pieceOf(ordinal: Int, startMillis: Int, endMillis: Int, text: String, isFailed: Boolean) =
    "INSERT INTO transcript_pieces (run_id, ordinal, begin_sample, end_sample, text, is_failed) VALUES (1, $ordinal, ${startMillis * SAMPLES_PER_MILLI}, ${endMillis * SAMPLES_PER_MILLI}, " +
        "${text.quoted()}, ${if (isFailed) 1 else 0})"

fun String?.quoted(): String = if (this == null) "NULL" else "'${replace("'", "''")}'"

/**
 * 전사가 끝난 녹음 하나만 든 앱의 자료를 만든다. 소리는 [seconds] 초짜리 무음이다.
 *
 * [version] 버전의 앱이 만든 것과 같은 DB 를 새로 만들므로 앱을 열기 전에 부른다. [then] 은 전사를 넣은 뒤에 실행한다.
 */
fun MalgyeolRobot.seedRecording(
    title: String,
    seconds: Int,
    lines: List<SeedLine>,
    version: Int = LATEST,
    then: List<String> = emptyList(),
    changes: List<Reworded> = emptyList(),
) {
    val recording = seedAudio(RECORDING, title, seconds)
    sql(schemaStatements(testAsset("$SCHEMAS/$version.json")) + recording + transcriptStatements(RECORDING, lines, version, changes = changes) + then)
}

/** [seconds] 초짜리 무음을 녹음 [id] 의 자리에 두고, 그 녹음의 행을 넣는 SQL 을 돌려준다. */
fun MalgyeolRobot.seedAudio(id: String, title: String, seconds: Int): String {
    val bytes = seconds * 1000 * SAMPLES_PER_MILLI * 2
    val audio = "files/recordings/$id/audio.wav"
    writeAppFile(audio, wavHeader(bytes))
    // 늘어난 자리는 0, 곧 무음이다.
    shell("run-as $packageName truncate -s ${WAV_HEADER_BYTES + bytes} $audio")
    return "INSERT INTO recordings (id, title, created_at, duration_ms, size_bytes, state, is_recovered, is_favorite, sample_rate, channels) " +
        "VALUES ('$id', ${title.quoted()}, 1766970000000, ${seconds * 1000}, ${WAV_HEADER_BYTES + bytes}, 'SAVED', 0, 0, 16000, 1)"
}

private fun wavHeader(dataBytes: Int): ByteArray =
    ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(WAV_HEADER_BYTES - 8 + dataBytes).put("WAVEfmt ".toByteArray()).putInt(16)
        .putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
        .put("data".toByteArray()).putInt(dataBytes)
        .array()

/**
 * [table] 에 [change](INSERT 나 UPDATE)할 때 [condition] 이면, 저장공간이 꽉 찬 것처럼 실패하게 하는 SQL.
 *
 * 정말로 꽉 채우면 무엇이 먼저 실패할지 정할 수 없다. 한 번 실패한 뒤에 다른 값으로 이어서 성공하는 것까지 보려고 값으로 가른다.
 */
fun refusing(change: String, table: String, condition: String): String =
    "CREATE TRIGGER refuse_$table BEFORE $change ON $table WHEN $condition BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END"

/** 녹음 [recording] 에 남긴 북마크(글이 null)와 메모를 넣는 SQL. */
fun markerStatements(recording: String, vararg markers: Pair<Int, String?>): List<String> = markers.map { (at, memo) ->
    "INSERT INTO markers (recording_id, position_ms, kind, text, created_at) " +
        "VALUES ('$recording', $at, '${if (memo == null) "BOOKMARK" else "MEMO"}', ${memo.quoted()}, 0)"
}

/** 지금 앱의 DB 버전. */
const val LATEST = 8

private const val SCHEMAS = "app.malgyeol.core.database.MalgyeolDatabase"
/** [seedRecording] 이 심는 녹음의 id. */
const val RECORDING = "seeded"
private const val SAMPLES_PER_MILLI = 16
private const val WAV_HEADER_BYTES = 44
