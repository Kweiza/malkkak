package app.malgyeol.core.common.text

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** 이름은 모두 지어낸 것이다. */
class TermFixesTest {
    /** 「잘못 적힌 말 → 고친 말」. */
    private fun fixed(before: String, after: String) = termsFixed(before, after).map { "${it.heard} → ${it.term}" }

    private fun assertNothing(vararg edits: Pair<String, String>) {
        for ((before, after) in edits) assertWithMessage("$before → $after").that(fixed(before, after)).isEmpty()
    }

    @Test
    fun `바뀐 자리에서 조사를 떼고 짝을 뽑는다`() {
        val expected = "유남국장 → 윤아 그룹장"
        for ((heard, term) in listOf(
            "유남국장이" to "윤아 그룹장이", "유남국장은" to "윤아 그룹장이", "유남국장에게는" to "윤아 그룹장에게는", "유남국장님께서" to "윤아 그룹장님께서",
            "유남국장입니다." to "윤아 그룹장입니다.", "“유남국장”," to "윤아 그룹장,", "유남국장이" to "윤아 그룹장", "유남국장" to "윤아 그룹장으로",
        )) {
            assertWithMessage("$heard → $term").that(fixed("그건 $heard 어제 정했습니다", "그건 $term 어제 정했습니다")).containsExactly(expected)
        }
        assertThat(fixed("큐알엠에스가 느려요", "QRMT가 느려요")).containsExactly("큐알엠에스 → QRMT")
        assertThat(fixed("오늘 figma를 봅시다", "오늘 Figma를 봅시다")).containsExactly("figma → Figma")
        assertThat(fixed("유남국장이요", "윤아 그룹장이요")).containsExactly(expected) // 한마디뿐인 줄
    }

    @Test
    fun `조사처럼 끝나는 이름은 자르지 않는다`() {
        assertThat(fixed("김하은 대리가 왔다", "김가은 대리가 왔다")).containsExactly("김하은 → 김가은")
        assertThat(fixed("김미나 대리가 왔다", "김지나 대리가 왔다")).containsExactly("김미나 → 김지나")
        assertThat(fixed("박서은이 하기로", "박서윤이 하기로")).containsExactly("박서은 → 박서윤")
        assertThat(fixed("이정은 대리가 왔다", "이정윤 대리가 왔다")).containsExactly("이정은 → 이정윤")
        for ((heard, term) in listOf("텐서플로" to "TensorFlow", "네이버 지도" to "Naver Map", "아시아나" to "Asiana", "텐스플로우" to "텐서플로", "주간회의" to "Weekly")) {
            assertThat(fixed("그건 $heard 쓰기로 했다", "그건 $term 쓰기로 했다")).containsExactly("$heard → $term")
        }
        assertThat(fixed("그건 텐서플로로 짰다", "그건 TensorFlow로 짰다")).containsExactly("텐서플로 → TensorFlow")
        // 조사로 보인 그 글자를 고쳤다.
        assertThat(fixed("저는 대시보도 일정을", "저는 대시보드 일정을")).containsExactly("대시보도 → 대시보드")
    }

    @Test
    fun `같은 조사는 양쪽에서 함께 뗀다`() {
        for ((edit, expected) in listOf(
            ("에이아이로" to "AI로") to "에이아이 → AI", ("에이아이랑" to "AI랑") to "에이아이 → AI", ("큐에이도" to "QA도") to "큐에이 → QA",
            ("피엠도" to "PM도") to "피엠 → PM", ("자바로" to "Java로") to "자바 → Java", ("구글만" to "Google만") to "구글 → Google",
            ("지라는" to "Jira는") to "지라 → Jira", ("김준도" to "김민준도") to "김준 → 김민준", ("이소라는" to "이보라는") to "이소라 → 이보라",
            ("유남국장으로" to "윤아로") to "유남국장 → 윤아", ("이정은" to "이경은") to "이정은 → 이경은", ("이종훈" to "이정은") to "이종훈 → 이정은",
        )) {
            assertWithMessage("$edit").that(fixed("그건 ${edit.first} 어제 정했습니다", "그건 ${edit.second} 어제 정했습니다")).containsExactly(expected)
        }
    }

    @Test
    fun `이름에 든 기호는 남기고 군말은 뺀다`() {
        assertThat(fixed("그건 씨플플로 짰습니다", "그건 C++로 짰습니다")).containsExactly("씨플플 → C++")
        assertThat(fixed("그건 닷넷, 자바 다", "그건 .NET, 자바 다")).containsExactly("닷넷 → .NET")
        for (filler in listOf("음", "어,", "그", "이제")) {
            assertThat(fixed("$filler 유남국장이 어제 정했습니다", "윤아 그룹장이 어제 정했습니다")).containsExactly("유남국장 → 윤아 그룹장")
        }
    }

    @Test
    fun `여러 곳을 고쳤으면 차례대로, 같은 짝은 한 번만 뽑는다`() {
        assertThat(fixed("유남국장이 말한 피그마를 유남국장은 오늘 처음 봤다", "윤아 그룹장이 말한 Figma를 윤아 그룹장은 오늘 처음 봤다"))
            .containsExactly("유남국장 → 윤아 그룹장", "피그마 → Figma").inOrder()
        // 잇달아 고친 둘은 조사에서 가른다.
        assertThat(fixed("유남국장이 피그마를 봤다", "윤아 그룹장이 Figma를 봤다")).containsExactly("유남국장 → 윤아 그룹장", "피그마 → Figma").inOrder()
        // 옆의 조사까지 고쳐도 이름만 남는다.
        assertThat(fixed("유남국장 말씀이 맞다", "윤아 그룹장 말씀은 맞다")).containsExactly("유남국장 → 윤아 그룹장")
    }

    @Test
    fun `조사, 띄어쓰기, 문장부호, 숫자만 바꾼 것은 뽑지 않는다`() = assertNothing(
        "회의 갔다가 회의를 했다" to "회의에서 갔다가 회의도 했다",
        "저는 유남국장이 좋다" to "저도 유남국장은 좋다",
        "유남국장 말은 맞다" to "유남국장님 말은 맞다",
        "윤아그룹장이 왔다" to "윤아 그룹장이 왔다",
        "윤아 그룹장이 왔다" to "윤아그룹장은 왔다",
        "네 그래서 왔다" to "네, 그래서… 왔다!",
        "회의는 15일 3시에 한다" to "회의는 16일 4시에 한다",
        "모두 삼백만 원 정도 든다" to "모두 300만 원 정도 든다",
        "대략 오십 프로 정도 된다" to "대략 50% 정도 된다",
    )

    @Test
    fun `이름으로 볼 수 없는 것은 뽑지 않는다`() = assertNothing(
        "내일까지 합니다" to "내일까지 했습니다",
        "그건 되요 정말" to "그건 돼요 정말",
        "저는 했는데 그건" to "저는 하지만 그건",
        "그건 하고 왔다" to "그건 했고 왔다",
        "그건 없어서 못 봤다" to "그건 없으니까 못 봤다",
        "거기 있는 것만 봤다" to "거기 있던 것만 봤다",
        "저는 봤다" to "제가 봤다",
        "나는 그건 봤다" to "너는 그건 봤다", // 한 글자
        "음 그건 봤다" to "그건 봤다",
        "그건 봤다" to "그건 어제 봤다",
        "" to "새로 적은 글",
        "지운 글" to "",
    )

    @Test
    fun `문장을 다시 쓴 것은 뽑지 않는다`() = assertNothing(
        "그거 내일 할게요" to "그건 모레 하죠",
        "오케이 좋아" to "네 좋습니다",
        "그렇구나" to "알겠습니다",
        "저는 그때 거기 안 갔고" to "제가 그날 거기에 못 갔고요",
        "이번 주에 유남국장 쪽이랑 일정 다시 맞춰 봐야" to "윤아 그룹장과 다음 주 일정을 조율해야",
        "그건 유남국장이 정했다" to "그건 지난번에 다 같이 모여서 정했다",
    )

    @Test
    fun `긴 줄에서 여러 곳을 고쳐도 뽑는다`() {
        val words = List(400) { "낱말$it" }
        fun line(first: String, last: String) = (listOf(first) + words + last).joinToString(" ")
        assertThat(fixed(line("유남국장이", "피그마를"), line("윤아 그룹장이", "Figma를"))).containsExactly("유남국장 → 윤아 그룹장", "피그마 → Figma").inOrder()
    }
}
