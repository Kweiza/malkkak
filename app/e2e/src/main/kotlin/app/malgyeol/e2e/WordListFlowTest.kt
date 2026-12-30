package app.malgyeol.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 홈과 설정에서 자주 쓰는 단어를 열어 넣고, 고치고, 찾고, 지운다. 받지 않는 말은 앱에 든 엔진이 가린다. */
@RunWith(AndroidJUnit4::class)
class WordListFlowTest {
    private val app = MalgyeolRobot()
    private val files = FilesApp(app)

    @Before
    fun setUp() {
        app.prepare()
        files.remove(FILE)
        app.launch()
    }

    private fun open() = app.tapDescription("자주 쓰는 단어")

    private fun openFromSettings() {
        app.tapDescription("설정")
        app.scrollToText("자주 쓰는 단어")
        app.tapText("자주 쓰는 단어")
    }

    @After
    fun tearDown() {
        app.forceStop()
        files.close()
        files.remove(FILE)
    }

    /** 단어 하나를 넣고 CSV 로 내보낼 자리를 고르러 갔다. */
    private fun export() {
        open()
        app.tapText("단어 넣기")
        app.typeText("클로바노트", field = 0)
        app.tapText("저장")
        app.seeText("단어 1개")
        app.tapDescription("더 보기")
        app.tapText("CSV 파일로 내보내기")
        app.see(files.saveButton)
    }

    @Test
    fun 내보낼_자리를_고르는_동안_화면을_돌려도_저장한다() {
        export()
        app.rotated {
            files.saveAs(FILE, given = "말깍 자주 쓰는 단어.csv")
            app.seeText("저장했어요")
            app.tapText("확인")
        }
        assertThat(files.read(FILE)).contains("클로바노트")
    }

    @Test
    fun 내보낼_자리를_고르는_동안_앱이_꺼져도_저장한다() {
        export()
        app.killBehind()
        files.saveAs(FILE, given = "말깍 자주 쓰는 단어.csv")
        app.seeText("저장했어요")
        app.tapText("확인")
        assertThat(files.read(FILE)).contains("클로바노트")
        app.seeText("단어 1개")
    }

    @Test
    fun 단어장을_내보내지_못하면_빈_파일을_남기지_않는다() {
        export()
        app.shell("run-as ${app.packageName} rm -r cache/exports")
        files.saveAs(FILE, given = "말깍 자주 쓰는 단어.csv")
        app.seeText("내보내지 못했어요")
        assertThat(files.has(FILE)).isFalse()
    }

    @Test
    fun 홈에서_바로_열어_단어를_넣고_홈으로_돌아온다() {
        app.see(By.desc("설정"))
        open()
        app.tapText("단어 넣기")
        app.typeText("클로바노트", field = 0)
        app.tapText("저장")
        app.seeText("단어 1개")
        app.tapDescription("뒤로")
        app.seeText("아직 녹음이 없어요")

        // 다시 열어도, 설정에서 열어도 같은 단어장이다.
        open()
        app.seeText("클로바노트")
        app.device.pressBack()
        app.seeText("아직 녹음이 없어요")
        openFromSettings()
        app.seeText("클로바노트")
    }

    @Test
    fun 뒤로를_잇달아_두_번_눌러도_홈이_남는다() {
        open()
        app.tapTwice(By.desc("뒤로"))
        app.gone(By.text("단어 넣기"))
        // 물러나는 동안에는 없어질 홈도 잠깐 비친다. 다시 눌러 지는 것까지 본다.
        open()
        app.seeText("단어 넣기")
    }

    @Test
    fun 받지_않는_말은_그_칸에서_까닭을_알린다() {
        openFromSettings()
        app.tapText("단어 넣기")
        app.seeText("소리 나는 대로, 또는 글에 잘못 적힌 그대로 한 줄에 하나씩 적으세요. 없어도 돼요.")
        app.typeText("system", field = 0)
        app.seeText("영어 단어는 발음도 적어야 잘 알아들어요. 한 줄에 하나씩 적으세요.")
        app.typeText("아", field = 1)
        app.tapText("저장")
        app.seeText("‘아’: $TOO_SHORT")
        app.typeText("아", field = 0)
        app.typeText("시스템", field = 1)
        app.tapText("저장")
        app.seeText(TOO_SHORT)
        app.typeText("가".repeat(41), field = 0)
        app.tapText("저장")
        app.seeText("너무 길어요. 한글로 40자까지 적을 수 있어요.")
        app.typeText("system", field = 0)
        app.typeText((1..9).joinToString("\n") { "시스템$it" }, field = 1)
        app.tapText("저장")
        app.seeText("발음은 단어마다 8개까지 넣을 수 있어요.")
        app.typeText("시스템", field = 1)
        app.tapText("저장")
        app.seeText("단어 1개")
        app.seeText("시스템")
        app.device.pressBack()
        app.scrollToText("넣어 둔 단어 1개")
    }

    @Test
    fun 화살표로_적으면_두_칸에_나눠_보여_주고_다시_저장할_때_넣는다() {
        open()
        app.tapText("단어 넣기")
        app.typeText("김민중 팀장 -> 김민준 팀장", field = 0)
        app.tapText("저장")
        app.seeText("화살표 앞뒤를 두 칸에 나눠 넣었어요. 맞으면 저장하세요.")
        app.see(By.clazz("android.widget.EditText").text("김민준 팀장"))
        app.see(By.clazz("android.widget.EditText").text("김민중 팀장"))
        app.seeText("글에는 ‘김민중 팀장’ 대신 ‘김민준 팀장’ 꼴로 적어요.")
        app.tapText("저장")
        app.seeText("단어 1개")
        app.seeText("김민준 팀장")
        app.seeText("김민중 팀장")

        app.tapDescription("더 보기")
        app.tapText("여러 개 붙여 넣기")
        app.typeText("QRMS → QRMT\n클로바노트 →")
        app.seeText("글에는 ‘QRMS’ 대신 ‘QRMT’ 꼴로 적어요.")
        app.tapText("단어 2개 넣기")
        app.see(By.textContains("‘클로바노트 →’: 화살표는 빼고 적어 주세요."))
        app.tapText("확인")
        app.device.pressBack()
        app.seeText("단어 2개")
        app.seeText("QRMS")
    }

    @Test
    fun 적지_못하면_쓰던_단어와_붙여_넣은_글이_그대로_남는다() {
        app.seeText("아직 녹음이 없어요")
        app.forceStop()
        app.sql(listOf(refusing("INSERT", "dictionary_terms", "NEW.text = '적지못할말'")))
        app.launch()
        open()
        app.tapText("단어 넣기")
        app.typeText("적지못할말", field = 0)
        app.typeText("발음", field = 1)
        app.tapText("저장")
        app.acknowledgeNotSaved()
        app.seeText("적지못할말")
        app.seeText("발음")
        app.tapText("취소")

        app.tapDescription("더 보기")
        app.tapText("여러 개 붙여 넣기")
        app.typeText("클로바노트\n적지못할말")
        app.tapText("단어 2개 넣기")
        app.acknowledgeNotSaved()
        app.see(By.text("클로바노트\n적지못할말"))
        app.typeText("클로바노트")
        app.tapText("단어 1개 넣기")
        app.seeText("단어 1개를 넣었어요")
        app.tapText("확인")
        app.seeText("단어 1개")
    }

    @Test
    fun 적는_동안에는_더_친_글자가_들어가지_않는다() {
        open()
        app.tapText("단어 넣기")
        app.typeText("클로바노트", field = 0)
        app.saveWhileTyping()
        app.seeText("단어 1개")
        app.seeText("클로바노트")

        app.tapDescription("더 보기")
        app.tapText("여러 개 붙여 넣기")
        app.typeText("말결")
        app.saveWhileTyping("단어 1개 넣기")
        app.seeText("단어 1개를 넣었어요")
        app.tapText("확인")
        app.seeText("단어 2개")
        app.seeText("말결")
    }

    @Test
    fun 여러_개를_붙여_넣고_찾아서_지운다() {
        open()
        app.tapDescription("더 보기")
        app.tapText("여러 개 붙여 넣기")
        app.typeText("Figma, 피그마, 픽마\n클로바노트\n아\nGitHub, 아")
        app.tapText("단어 4개 넣기")
        app.seeText("단어 3개를 넣었어요")
        app.see(By.textContains("넣지 못한 말이 있어요.\n‘아’: $TOO_SHORT\n\n넣지 못한 말은 붙여 넣는 칸에 남겨 뒀어요."))
        app.tapText("확인")
        // 넣지 못한 것만 남은 칸으로 돌아온다.
        app.see(By.clazz("android.widget.EditText").text("아\nGitHub, 아"))
        app.device.pressBack()
        app.seeText("단어 3개")
        app.seeText("피그마, 픽마")
        app.seeText("발음을 적으면 더 잘 알아들어요")

        app.tapDescription("단어나 발음 찾기")
        app.typeText("클로바 노트")
        app.gone(By.text("Figma"))
        app.tapText("클로바노트")
        app.seeText("단어 고치기")
        app.tapText("삭제")
        app.seeText("단어를 지울까요?")
        app.tapText("삭제")
        app.seeText("찾는 단어가 없어요.")
        app.tapDescription("뒤로")
        app.seeText("단어 2개")
    }

    @Test
    fun 찾던_단어를_열면_창이_처음_뜬_자리에_머문다() {
        open()
        app.tapText("단어 넣기")
        app.typeText("클로바노트", field = 0)
        app.tapText("저장")
        app.seeText("단어 1개")
        app.tapDescription("단어나 발음 찾기")
        app.typeText("클로바 노트")
        app.opensInPlace("단어 고치기") { app.tapText("클로바노트") }
    }

    @Test
    fun 적는_동안에는_창이_자판_위로_올라가고_가로에서도_칸이_다_보인다() {
        open()
        app.tapText("단어 넣기")
        app.raiseKeyboard()
        app.tapText("취소") // 가려 있으면 누르지 못한다.
        app.gone(By.text("취소"))
        app.rotated {
            app.tapText("단어 넣기")
            val height = app.inputHeight()
            app.raiseKeyboard()
            assertThat(app.inputHeight()).isAtLeast(height - 1) // 자리가 바뀌면 반올림이 달라진다.
            app.closeSheet("단어 넣기")
        }
    }

    private companion object {
        const val FILE = "말깍시험단어장.csv"
        const val TOO_SHORT = "소리로 알아듣기에 너무 짧아요. 한글, 영문, 숫자로 더 길게 적어 주세요."
    }
}
