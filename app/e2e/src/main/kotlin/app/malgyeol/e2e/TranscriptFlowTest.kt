package app.malgyeol.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 전사가 끝난 녹음을 심어 두고, 결과 화면에서 고치고 되돌리고 내보낸다. 셈의 자세한 갈래는 단위 시험이 본다. */
@RunWith(AndroidJUnit4::class)
class TranscriptFlowTest {
    private val app = MalgyeolRobot()

    @Before
    fun setUp() {
        check(app.isEmulator) { "DB 를 심는 sqlite3 는 에뮬레이터에만 있다" }
        app.prepare()
    }

    @After
    fun tearDown() = app.forceStop()

    private fun open(version: Int = LATEST, then: List<String> = emptyList()) {
        app.seedRecording(TITLE, seconds = 90, LINES, version, then)
        openAgain()
    }

    private fun openAgain() {
        app.launch()
        app.tapText(TITLE)
        app.see(By.text("자주 쓰는 단어"))
    }

    private fun openLineMenu(spokenTime: String) {
        val more = By.desc("$spokenTime 줄 더 보기")
        app.scrollTo(more)
        app.tap(more)
    }

    private fun openLine(spokenTime: String, task: String) {
        openLineMenu(spokenTime)
        app.tapText(task)
    }

    private fun edit(spokenTime: String, text: String) {
        openLine(spokenTime, "글 고치기")
        app.typeText(text)
        app.tapText("저장")
        app.seeText("글을 고쳤어요.")
    }

    /** 화자 창을 열고 [speaker] 를 누른다. 창이 다 열리기 전에는 뒤의 줄에 적힌 같은 이름이 눌린다. */
    private fun openSpeaker(speaker: String, count: Int) {
        app.tapText("화자 ${count}명")
        app.see(SPEAKERS_NOTE)
        app.tapText(speaker)
    }

    @Test
    fun 글을_고치면_남고_원문과_견주고_되돌릴_수_있다() {
        open()
        edit("10초", EDITED)
        app.seeText(EDITED)
        app.seeText("고침")
        app.tapText("되돌리기")
        app.seeText(ORIGINAL)
        app.gone(By.text(EDITED))

        edit("10초", EDITED)
        app.forceStop()
        openAgain()
        app.seeText(EDITED)
        app.tapText("원문")
        app.seeText(ORIGINAL)
        app.gone(By.text(EDITED))
        app.tapText("고친 글")
        app.seeText(EDITED)

        openLine("10초", "원문으로 되돌리기")
        app.seeText(ORIGINAL)
        app.gone(By.text(EDITED))
        // 되돌린 것도 기록이라 다시 되돌릴 수 있다. 기록은 나중 것이 위에 있다.
        app.tapText("고친 기록")
        app.see(By.textStartsWith("되돌려도 그 뒤에"))
        app.tapText("되돌리기")
        app.seeText("되돌렸어요.")
        app.device.pressBack()
        app.seeText(EDITED)
    }

    @Test
    fun 화자의_이름을_바꾸고_합치고_떼고_나눈다() {
        open()
        openSpeaker("화자 1", count = 3)
        app.tapText("화자 이름 바꾸기")
        app.typeText("박 팀장")
        app.tapText("저장")
        app.see(SPEAKERS_NOTE)
        app.seeText("박 팀장")
        app.closeSheet("화자")
        app.gone(By.text("화자 1"))

        openSpeaker("화자 3", count = 3)
        app.tapText("다른 화자와 합치기")
        app.seeText("화자 3의 말을 누구와 합칠까요?")
        app.tapText("화자 2")
        app.seeText("화자 2명")
        app.gone(By.text("화자 3"))

        openSpeaker("화자 2", count = 2)
        app.tapText("화자 3 다시 떼어 내기")
        app.seeText("화자 3명")

        openSpeaker("화자 2", count = 3)
        app.tapText("두 화자로 나누기")
        app.tapText("확인")
        // 이 화자의 줄만 남는다.
        app.gone(By.text(THIRD))
        app.scrollToText(QUESTION)
        app.tapText(QUESTION)
        app.seeText("1줄 고름")
        app.tapText("화자 바꾸기")
        app.seeText("1줄을 말한 사람")
        app.tapText("새 화자")
        app.seeText("화자 4명")
        app.scrollToText(QUESTION)
        app.seeText("화자 4")

        // 원문에는 고친 화자가 섞이지 않는다. 붙인 이름은 남는다.
        app.scrollBackTo(By.text("원문"))
        app.tapText("원문")
        app.scrollToText(QUESTION)
        app.gone(By.text("화자 4"))
        app.scrollBackTo(By.text("박 팀장"))
    }

    @Test
    fun 글을_적는_동안에는_더_친_글자가_들어가지_않는다() {
        open()
        openLine("10초", "글 고치기")
        app.typeText(EDITED)
        app.saveWhileTyping()
        app.seeText("글을 고쳤어요.")
        app.seeText(EDITED)
    }

    @Test
    fun 적지_못하면_쓰던_글과_이름이_창에_남아_다시_저장할_수_있다() {
        open(
            then = listOf(
                refusing("UPDATE", "utterances", "NEW.edited_text = '적지 못할 글'"),
                refusing("UPDATE", "speakers", "NEW.name = '적지 못할 이름'"),
            ),
        )
        openLine("10초", "글 고치기")
        app.typeText("적지 못할 글")
        app.tapText("저장")
        app.acknowledgeNotSaved()
        app.seeText("글 고치기")
        app.seeText("적지 못할 글")
        app.typeText(EDITED)
        app.tapText("저장")
        app.seeText("글을 고쳤어요.")
        app.seeText(EDITED)

        openSpeaker("화자 1", count = 3)
        app.tapText("화자 이름 바꾸기")
        app.typeText("적지 못할 이름")
        app.tapText("저장")
        app.acknowledgeNotSaved()
        app.seeText("적지 못할 이름")
        app.typeText("박 팀장")
        app.tapText("저장")
        app.see(SPEAKERS_NOTE)
        app.seeText("박 팀장")
    }

    @Test
    fun 단어를_넣으면_이_녹음도_바꿀지_묻고_한_번에_바꾸고_되돌린다() {
        open()
        app.tapText("자주 쓰는 단어")
        app.tapText("단어 넣기")
        app.typeText("대시보드", field = 0)
        app.typeText("대시보도", field = 1)
        app.tapText("저장")
        app.seeText("이 녹음도 바꿀까요?")
        app.tapText("바꿀 곳 보기")
        app.tapText("2군데 바꾸기")
        app.seeText("단어를 바꿨어요.")
        app.seeText(EDITED)
        app.scrollToText("대시보드 확인했습니다")

        app.scrollBackTo(By.text("고친 기록"))
        app.tapText("고친 기록")
        app.seeText("자주 쓰는 단어로 2줄 바꿈")
        app.tapText("되돌리기")
        app.seeText("되돌림")
        app.device.pressBack()
        app.seeText(ORIGINAL)
        app.scrollToText(THIRD)
    }

    /** 이름과 직함은 지어낸 것이다. */
    @Test
    fun 고친_말을_자주_쓰는_단어에_권하고_같은_녹음의_다른_자리도_바꾸고_되돌린다() {
        val lines = listOf(
            Spoken(0, 1000 to "유남국장이", 1500 to "일정을", 2000 to "정했습니다"),
            Spoken(1, 10_000 to "그건", 10_500 to "유남국장님께", 11_000 to "여쭤볼게요"),
            Spoken(0, 20_000 to "윤하국장은", 20_500 to "내일", 21_000 to "옵니다"),
        )
        val second = lines[1].text
        val secondFixed = second.replace("유남국장", "윤아 그룹장")
        fun seeField(text: String) = app.see(By.clazz("android.widget.EditText").text(text))
        app.seedRecording(TITLE, seconds = 30, lines)
        openAgain()

        edit("1초", "윤아 그룹장이 일정을 정했습니다")
        app.seeText("다음 전사부터 ‘유남국장’ 대신 ‘윤아 그룹장’ 꼴로 적을까요?")
        app.tapText(OFFER)
        seeField("윤아 그룹장")
        app.rotated { seeField("유남국장") }
        app.tapText("저장")
        app.seeText("이 녹음도 바꿀까요?")
        app.tapText("바꿀 곳 보기")
        // 화면을 돌려도 이미 넣은 단어의 창이 다시 뜨지 않는다.
        app.rotated { app.seeText("1군데 바꾸기") }
        app.staysAway(By.text("저장"))
        app.tapText("1군데 바꾸기")
        app.seeText("단어를 바꿨어요.")
        app.seeText(secondFixed)
        app.tapText("고친 기록")
        app.seeText("자주 쓰는 단어로 1줄 바꿈")
        app.tapText("되돌리기") // 나중 것이 위에 있다.
        app.seeText("되돌림")
        app.device.pressBack()
        app.seeText(second)
        app.seeText("윤아 그룹장이 일정을 정했습니다")

        // 단어장에 있는 짝은 다시 권하지 않는다.
        edit("10초", secondFixed)
        app.staysAway(By.text(OFFER))

        // 바른 말이 이미 있으면 그 단어에 한 줄을 더한다. 그만두면 고치던 글로 돌아온다.
        edit("20초", "윤아 그룹장은 내일 옵니다")
        app.tapText(OFFER)
        app.seeText("단어 고치기")
        seeField("윤하국장\n유남국장")
        app.tapText("취소")
        app.seeText("윤아 그룹장은 내일 옵니다")
    }

    @Test
    fun 단어로_바꿔_적은_곳을_눌러_들린_말을_보고_하나씩_또는_모두_되돌린다() {
        val lines = listOf(
            Spoken(0, 1000 to "이제", 1500 to "Figma를", 2000 to "봅니다"),
            Spoken(1, 10_000 to "새", 10_500 to "Figma는", 11_000 to "좋아요"),
        )
        val (first, second) = lines.map { it.text }
        app.seedRecording(TITLE, seconds = 30, lines, changes = listOf(Reworded(0, 1, "Figma", "피그마를"), Reworded(1, 1, "Figma", "픽마는")))
        openAgain()
        app.see(By.textStartsWith("점선을 그은 말은"))
        app.tapWord(first, "Figma를")
        app.seeText("원래 들린 말: 피그마를")
        app.tapText("들린 말로 되돌리기")
        app.seeText("원래 들린 말로 적었어요.")
        app.seeText("이제 피그마를 봅니다")
        app.seeText(second)
        app.tapText("되돌리기")
        app.seeText(first)

        app.performAccessibilityAction("단어로 바꿔 적은 말 1곳 보기")
        app.seeText("원래 들린 말: 피그마를")
        app.tapText("Figma를")
        app.seeText("들린 말로 되돌리기")
        app.device.pressBack()
        app.gone(By.text("들린 말로 되돌리기"))

        app.tapWord(second, "Figma는")
        app.seeText("원래 들린 말: 픽마는")
        app.tapText("‘Figma’ 2군데 모두 되돌리기")
        app.seeText("이제 피그마를 봅니다")
        app.seeText("새 픽마는 좋아요")
        app.gone(By.textStartsWith("점선을 그은 말은"))
        app.tapText("원문")
        app.seeText(first)
        app.tapText("고친 글")

        // 되돌린 자리를 이미 전사한 글의 바꾸기가 다시 권하지 않는다.
        app.tapText("자주 쓰는 단어")
        app.tapText("단어 넣기")
        app.typeText("Figma", field = 0)
        app.typeText("피그마", field = 1)
        app.seeText("글에는 ‘피그마’ 대신 ‘Figma’ 꼴로 적어요.")
        app.tapText("저장")
        app.seeText("이 녹음에는 바꿀 곳이 없어요.")
        app.device.pressBack()
        app.tapText("고친 기록")
        app.seeText("단어로 바꿔 적은 말을 2줄에서 되돌림")
    }

    @Test
    fun 글에서_찾아_차례로_옮겨_간다() {
        open()
        app.tapDescription("글에서 찾기")
        app.typeText("대시보도")
        app.see(By.desc("2곳 가운데 1번째"))
        app.tapDescription("다음 결과")
        app.see(By.desc("2곳 가운데 2번째"))
        app.seeText(THIRD)
        app.tapDescription("다음 결과")
        app.see(By.desc("2곳 가운데 1번째"))
        app.tapDescription("이전 결과")
        app.see(By.desc("2곳 가운데 2번째"))
        app.typeText("없는 말")
        app.see(By.desc("찾는 말이 없어요"))
        app.tapDescription("찾기 끝내기")
        app.see(By.desc("글에서 찾기"))
    }

    @Test
    fun 낱말을_누르면_그_낱말부터_들린다() {
        open()
        app.scrollToText(ORIGINAL)
        // 이 줄은 10초에 시작하고 이 낱말은 50초에 있다.
        app.tapWord(ORIGINAL, "배포는")
        app.see(By.desc("일시정지"))
        val later = app.playbackSeconds()
        assertThat(later).isAtLeast(50)
        app.tapWord(ORIGINAL, "일정을")
        app.tapDescription("일시정지")
        app.see(By.desc("재생"))
        assertThat(app.playbackSeconds()).isIn(11..<50)
    }

    @Test
    fun 휴대폰을_돌려도_열어_둔_창이_남는다() {
        open()
        openLineMenu("10초")
        app.rotated { app.seeText("이 줄에 북마크") }
    }

    @Test
    fun 고친_뒤에_내보내면_고른_판의_글과_화자와_줄만_나간다() {
        open(then = listOf("UPDATE speakers SET name = '박 팀장' WHERE id = 1"))
        // 「대시보도」 자리에 두 낱말을 쓰고, 없던 「꼭」 을 끼운다.
        edit("10초", "저는 대시보드 전체 일정을 말하겠습니다 배포는 꼭 다음 주입니다")
        openLine("1초", "글 고치기")
        app.placeCursorBefore("시작하겠습니다")
        app.tapText("커서 자리에서 줄 나누기")
        app.seeText("줄을 나눴어요.")
        edit("1분 10초", "")
        app.seeText("지운 줄이에요.")
        openLine("1분 20초", "화자 바꾸기")
        app.seeText("1줄을 말한 사람")
        app.tapText("화자 3")
        app.seeText("화자를 바꿨어요.")

        app.tapDescription("더 보기")
        app.tapText("내보내기")
        app.seeText("내보낼 것")
        app.tapText("자막 (SRT)")
        assertThat(share("srt")).isEqualTo(EDITED_SRT)
        app.tapText("데이터 (JSON)")
        val edited = JSONObject(share("json")).getJSONArray("utterances")
        val lines = List(edited.length()) { edited.getJSONObject(it) }
        assertThat(lines.map { it.getString("text") }).containsExactly(
            "오늘 회의를", "시작하겠습니다", "저는 대시보드 전체 일정을 말하겠습니다 배포는 꼭 다음 주입니다", THIRD, QUESTION,
        ).inOrder()
        val spans = lines[2].getJSONArray("spans").let { spans -> List(spans.length()) { spans.getJSONObject(it) } }
        assertThat(spans.map { it.getString("text") to it.opt("start_ms") }).containsExactly(
            "저는" to 10_000, "대시보드 전체" to 10_500, "일정을" to 11_000, "말하겠습니다" to 11_500,
            "배포는" to 50_000, "꼭" to null, "다음" to 50_500, "주입니다" to 51_000,
        ).inOrder()

        app.scrollToText("고친 글")
        app.tapText("고친 글")
        val original = JSONObject(share("json")).getJSONArray("utterances")
        assertThat(List(original.length()) { original.getJSONObject(it).getString("text") })
            .containsExactlyElementsIn(LINES.map { it.text }).inOrder()
        app.scrollBackTo(By.text("자막 (SRT)"))
        app.tapText("자막 (SRT)")
        assertThat(share("srt")).isEqualTo(ORIGINAL_SRT)
    }

    /** 공유 창에 넘긴 파일의 내용. 창은 그냥 닫는다. */
    private fun share(extension: String): String {
        app.shell("run-as ${app.packageName} rm -rf cache/exports")
        app.tapText("공유")
        app.see(By.textContains("$TITLE.$extension"))
        app.device.pressBack()
        app.see(By.text("저장").pkg(app.packageName))
        return app.readAppFile(app.appFiles("cache/exports -type f")).replace("\r", "")
    }

    /** 글자의 모양은 화면에서만 보이므로, 같은 것을 읽어 주는 말로 본다. */
    @Test
    fun 다시_들어_찾은_말은_알아볼_수_있고_고치면_그_말의_표시만_없어진다() {
        open(then = listOf("UPDATE words SET is_recovered = 1 WHERE start_ms IN (11000, 11500) OR piece = 2"))
        assertThat(stateOf(ORIGINAL)).isEqualTo("다시 들어 찾은 말: 일정을 말하겠습니다")
        app.scrollToText(THIRD)
        assertThat(stateOf(THIRD)).isEqualTo("모두 다시 들어 찾은 말이에요")

        val edited = ORIGINAL.replace("말하겠습니다", "말씀드리겠습니다")
        app.scrollBackTo(By.text(ORIGINAL))
        edit("10초", edited)
        assertThat(stateOf(edited)).isEqualTo("다시 들어 찾은 말: 일정을")
        app.forceStop()
        openAgain()
        assertThat(stateOf(edited)).isEqualTo("다시 들어 찾은 말: 일정을")
        app.tapText("원문")
        assertThat(stateOf(ORIGINAL)).isEqualTo("다시 들어 찾은 말: 일정을 말하겠습니다")
    }

    private fun stateOf(line: String): String = app.on(By.text(line)) { it.accessibilityNodeInfo.stateDescription.toString() }

    @Test
    fun 버전_1_의_DB_를_열면_고친_글과_기록과_합친_화자가_그대로다() {
        val byDictionary = "저는 대시보드 일정을 말하겠습니다 배포는 다음 주입니다"
        val byHand = "저는 대시보드 일정을 말씀드리겠습니다 배포는 다음 주입니다"
        open(
            version = 1,
            then = listOf(
                "UPDATE speakers SET name = '박 팀장' WHERE id = 1",
                "UPDATE speakers SET merged_into = 2 WHERE id = 3",
                "UPDATE utterances SET edited_text = '$byHand' WHERE id = 2",
                "INSERT INTO utterance_edits VALUES (1, 2, NULL, '$byDictionary', 'DICTIONARY', 6), (2, 2, '$byDictionary', '$byHand', 'USER', 7)",
            ),
        )
        app.seeText("화자 2명")
        app.seeText("박 팀장")
        app.seeText(byHand)
        app.tapText("고친 기록")
        app.seeText("자주 쓰는 단어로 1줄 바꿈")
        app.tapText("되돌리기")
        app.seeText("되돌렸어요.")
        app.device.pressBack()
        app.seeText(byDictionary)
        app.tapText("원문")
        app.seeText(ORIGINAL)
        app.scrollToText(THIRD)
        app.seeText("화자 3")

        app.forceStop()
        assertThat(app.sql(listOf("PRAGMA user_version", "PRAGMA foreign_key_check"))).isEqualTo("$LATEST")
    }

    private companion object {
        /** 파일 이름이 셸 명령에 그대로 들어가므로 빈칸이 없어야 한다. */
        const val TITLE = "심은회의"
        const val OFFER = "자주 쓰는 단어에 넣기"
        val SPEAKERS_NOTE = By.textStartsWith("말한 시간은 줄의")

        val LINES = listOf(
            Spoken(0, 1000 to "오늘", 1500 to "회의를", 2000 to "시작하겠습니다"),
            Spoken(
                1, 10_000 to "저는", 10_500 to "대시보도", 11_000 to "일정을", 11_500 to "말하겠습니다",
                50_000 to "배포는", 50_500 to "다음", 51_000 to "주입니다",
            ),
            Spoken(2, 60_000 to "대시보도", 60_500 to "확인했습니다"),
            Spoken(0, 70_000 to "음", 70_500 to "그러니까"),
            Spoken(1, 80_000 to "질문", 80_500 to "있으신가요"),
        )
        val ORIGINAL = LINES[1].text
        val EDITED = ORIGINAL.replace("대시보도", "대시보드")
        val THIRD = LINES[2].text
        val QUESTION = LINES[4].text

        /** 나눈 줄, 바꾼 화자, 지운 줄이 드러난다. 새로 쓴 말은 덩어리의 시각이나 앞말의 자막을 따른다. */
        val EDITED_SRT = """
            1
            00:00:01,000 --> 00:00:02,000
            박 팀장: 오늘 회의를

            2
            00:00:02,000 --> 00:00:03,000
            박 팀장: 시작하겠습니다

            3
            00:00:10,000 --> 00:00:11,900
            화자 2: 저는 대시보드 전체 일정을
            말하겠습니다

            4
            00:00:50,000 --> 00:00:51,400
            화자 2: 배포는 꼭 다음 주입니다

            5
            00:01:00,000 --> 00:01:01,000
            화자 3: 대시보도 확인했습니다

            6
            00:01:20,000 --> 00:01:21,000
            화자 3: 질문 있으신가요
        """.trimIndent()
        val ORIGINAL_SRT = """
            1
            00:00:01,000 --> 00:00:02,400
            박 팀장: 오늘 회의를 시작하겠습니다

            2
            00:00:10,000 --> 00:00:11,900
            화자 2: 저는 대시보도 일정을
            말하겠습니다

            3
            00:00:50,000 --> 00:00:51,400
            화자 2: 배포는 다음 주입니다

            4
            00:01:00,000 --> 00:01:01,000
            화자 3: 대시보도 확인했습니다

            5
            00:01:10,000 --> 00:01:11,000
            박 팀장: 음 그러니까

            6
            00:01:20,000 --> 00:01:21,000
            화자 2: 질문 있으신가요
        """.trimIndent()
    }
}
