package app.malgyeol.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import java.util.regex.Pattern
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 내보내기 화면에서 고른 것이 고른 자리와 공유 창으로만 나간다. 형식마다의 내용은 core/export 의 기준 출력이 본다. */
@RunWith(AndroidJUnit4::class)
class ExportFlowTest {
    private val app = MalgyeolRobot()
    private val shared = SharedFiles(app.packageName)
    private val saveButton = By.text(Pattern.compile("(?i)save|저장")).pkg(Pattern.compile(".*documentsui"))

    @Before
    fun setUp() {
        app.clearTestData()
        app.device.wakeUp()
        app.shell("wm dismiss-keyguard")
        app.grantPermissions()
        app.shell("rm -f $SAVED.m4a $SAVED.srt")
        app.shell("run-as ${app.packageName} rm -rf cache/exports")
        shared.share(listOf(shared.add(SharedFiles.SHORT, "$TITLE.m4a")))
        app.see(By.textContains("가져왔어요"))
        app.tapText("닫기")
        // 저장할 자리에 같은 이름이 있으면 파일 앱이 이름을 바꾼다.
        shared.remove()
    }

    @After
    fun tearDown() {
        app.forceStop()
        listOf("com.google.android.documentsui", "com.android.documentsui").forEach { app.shell("am force-stop $it") }
        app.shell("rm -f $SAVED.m4a $SAVED.srt")
        shared.remove()
    }

    private fun openExport() {
        app.tapDescription("더 보기")
        app.tapText("내보내기")
        app.seeText("내보낼 것")
    }

    private fun temporaryFiles() = app.appFiles("cache/exports -type f").lines().filter { "/exports/" in it }

    /** 엔진을 돌리지 않고, 전사와 화자 분리가 끝난 것과 같은 행을 넣는다. */
    private fun putTranscript() {
        app.forceStop()
        val recording = app.appFiles("files/recordings -name audio.wav").substringBeforeLast('/').substringAfterLast('/')
        app.writeAppFile("files/seed.sql", SEED.replace("RECORDING", recording))
        app.shell("run-as ${app.packageName} sqlite3 -init files/seed.sql databases/malgyeol.db .exit")
        app.launch()
    }

    @Test
    fun 전사가_없으면_소리만_받은_그대로_저장한다() {
        openExport()
        app.seeText("글과 자막은 전사가 끝난 녹음만 내보낼 수 있어요.")
        assertThat(app.on(By.hasDescendant(By.text("자막 (SRT)")).checkable(true)) { it.isEnabled }).isFalse()
        app.see(By.textContains("가져온 파일 그대로 · M4A"))

        app.tapText("저장")
        app.tap(saveButton)
        app.seeText("저장했어요")
        assertThat(app.shell("cmp $SAVED.m4a ${SharedFiles.SOURCE}/${SharedFiles.SHORT}")).isEmpty()
        app.tapText("확인")
        assertThat(temporaryFiles()).isEmpty()
    }

    @Test
    fun 전사가_있으면_고른_대로_자막을_저장한다() {
        putTranscript()
        openExport()
        app.tapText("자막 (SRT)")
        app.scrollToText("화자 이름")
        app.tapText("화자 이름")
        app.tapText("저장")
        app.tap(saveButton)
        app.seeText("저장했어요")
        assertThat(app.shell("cat $SAVED.srt").replace("\r", "")).isEqualTo(
            """
            1
            00:00:01,000 --> 00:00:02,600
            화자 1: 시험으로 넣은 문장입니다

            2
            00:00:04,000 --> 00:00:05,000
            화자 2 (추정): 네

            3
            00:00:20,000 --> 00:00:27,000
            (전사하지 못한 부분)
            """.trimIndent(),
        )
    }

    @Test
    fun 글을_공유하면_공유_창이_열리고_임시_파일은_하나만_남는다() {
        putTranscript()
        openExport()
        app.tapText("글 (TXT)")
        app.tapText("공유")
        app.see(By.textContains("$TITLE.txt"))
        assertThat(temporaryFiles()).hasSize(1)
        app.device.pressBack()
        app.seeText("내보낼 것")
    }

    private companion object {
        /** 셸 명령에 그대로 들어가므로 빈칸이 없어야 한다. */
        const val TITLE = "내보낼회의"
        const val SAVED = "/sdcard/Download/$TITLE"

        val SEED = """
            INSERT INTO processing_runs (id, recording_id, stage, state, processed_samples, total_samples, idle_starts, created_at, updated_at)
              VALUES (1, 'RECORDING', 'TRANSCRIBE', 'DONE', 1, 1, 0, 0, 0), (2, 'RECORDING', 'DIARIZE', 'DONE', 1, 1, 0, 0, 0);
            INSERT INTO transcript_pieces VALUES (1, 0, 0, 160000, '시험으로 넣은 문장입니다 네', 0), (1, 1, 320000, 640000, '', 1);
            INSERT INTO words VALUES (1, 0, 0, 1000, 1500, '시험으로', 'ALIGNER'), (1, 1, 0, 1500, 1900, '넣은', 'ALIGNER'),
              (1, 2, 0, 1900, 2600, '문장입니다', 'ALIGNER'), (1, 3, 0, 4000, 4300, '네', 'ALIGNER');
            INSERT INTO speakers (id, run_id, slot, name) VALUES (1, 2, 0, '김 팀장'), (2, 2, 1, NULL);
            INSERT INTO word_speakers VALUES (1, 0, 1, 0.9, 0, 0, NULL), (1, 1, 1, 0.9, 0, 0, NULL),
              (1, 2, 1, 0.9, 0, 0, NULL), (1, 3, 2, 0.4, 1, 0, NULL);
            INSERT INTO utterances (id, run_id, first_word, last_word, piece, start_ms, end_ms, speaker_id)
              VALUES (1, 2, 0, 2, NULL, 1000, 2600, 1), (2, 2, 3, 3, NULL, 4000, 4300, 2), (3, 2, NULL, NULL, 1, 20000, 40000, NULL);
        """.trimIndent()
    }
}
