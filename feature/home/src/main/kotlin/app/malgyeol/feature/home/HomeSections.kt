package app.malgyeol.feature.home

import java.time.LocalDate
import java.time.YearMonth

/** 목록을 나누는 날짜 묶음. 가까운 날은 하루씩, 지난 것은 달로 묶는다. */
internal sealed interface HomeSection {
    data object Today : HomeSection
    data object Yesterday : HomeSection
    data class Month(val month: YearMonth, val isThisYear: Boolean) : HomeSection
}

/** 가져온 파일의 시각은 녹음기의 시계를 따라 앞날일 수 있다. 「오늘」에 넣어 같은 달 묶음이 둘로 갈라지지 않게 한다. */
internal fun sectionOf(date: LocalDate, today: LocalDate): HomeSection = when {
    date >= today -> HomeSection.Today
    date == today.minusDays(1) -> HomeSection.Yesterday
    else -> HomeSection.Month(YearMonth.from(date), date.year == today.year)
}

/** 이미 줄 세워진 목록을 이어진 묶음으로 나눈다. 순서는 바꾸지 않는다. */
internal fun <T> List<T>.inSections(today: LocalDate, dateOf: (T) -> LocalDate): List<Pair<HomeSection, List<T>>> {
    val sections = mutableListOf<Pair<HomeSection, MutableList<T>>>()
    for (item in this) {
        val section = sectionOf(dateOf(item), today)
        if (sections.lastOrNull()?.first != section) sections += section to mutableListOf()
        sections.last().second += item
    }
    return sections
}
