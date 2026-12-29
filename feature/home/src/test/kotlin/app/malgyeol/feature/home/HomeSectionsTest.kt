package app.malgyeol.feature.home

import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Test

class HomeSectionsTest {
    private val today = LocalDate.of(2027, 1, 1)

    @Test
    fun `해가 바뀌어도 어제는 어제다`() {
        val dates = listOf(
            today, today, LocalDate.of(2026, 12, 31), LocalDate.of(2026, 12, 30), LocalDate.of(2026, 12, 1),
            LocalDate.of(2026, 11, 30),
        )
        assertThat(dates.inSections(today) { it }).containsExactly(
            HomeSection.Today to dates.subList(0, 2),
            HomeSection.Yesterday to dates.subList(2, 3),
            HomeSection.Month(YearMonth.of(2026, 12), isThisYear = false) to dates.subList(3, 5),
            HomeSection.Month(YearMonth.of(2026, 11), isThisYear = false) to dates.subList(5, 6),
        ).inOrder()
    }

    @Test
    fun `시계가 앞선 녹음이 있어도 같은 묶음이 두 번 나오지 않는다`() {
        val now = LocalDate.of(2026, 12, 29)
        val dates = listOf(now.plusDays(1), now, now.minusDays(1), LocalDate.of(2026, 12, 3))
        assertThat(dates.inSections(now) { it }).containsExactly(
            HomeSection.Today to dates.subList(0, 2),
            HomeSection.Yesterday to dates.subList(2, 3),
            HomeSection.Month(YearMonth.of(2026, 12), isThisYear = true) to dates.subList(3, 4),
        ).inOrder()
    }

    @Test
    fun `오래된순이면 묶음도 오래된 것부터다`() {
        val dates = listOf(LocalDate.of(2026, 12, 31), today)
        assertThat(dates.inSections(today) { it }.map { it.first })
            .containsExactly(HomeSection.Yesterday, HomeSection.Today).inOrder()
    }
}
