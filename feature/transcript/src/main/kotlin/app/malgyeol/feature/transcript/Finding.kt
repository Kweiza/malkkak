package app.malgyeol.feature.transcript

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * 글에서 찾은 곳들과, 그 가운데 지금 보는 것.
 *
 * @property query null 이면 찾는 중이 아니다.
 * @property arrival 홈에서 찾아 들어온 자리.
 */
internal class Finding(val query: String?, val matches: List<SearchMatch>, private val arrival: SearchMatch?, private val moved: MutableState<Int?>) {
    /** [matches] 가운데 몇 번째인가. 찾아 들어온 자리에서 이어 찾는다. */
    val chosen: Int get() = moved.value ?: maxOf(matches.indexOf(arrival), 0)

    val chosenMatch: SearchMatch? get() = if (query == null) arrival else matches.getOrNull(chosen)

    /** 글 위에 표시할 곳. */
    val marked: List<SearchMatch> = if (query == null) listOfNotNull(arrival) else matches

    fun move(by: Int) {
        if (matches.isNotEmpty()) moved.value = (chosen + by).mod(matches.size)
    }
}

/** 찾은 곳이 바뀔 때마다 목록을 그리로 옮긴다. */
@Composable
internal fun rememberFinding(viewModel: TranscriptViewModel, rows: List<TranscriptRow>, follower: Follower): Finding {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val matches by viewModel.matches.collectAsStateWithLifecycle()
    val arrival by viewModel.arrival.collectAsStateWithLifecycle()
    val finding = Finding(query, matches, arrival, rememberSaveable(query) { mutableStateOf(null) })
    LaunchedEffect(arrival) {
        val match = arrival?.takeIf { !viewModel.hasArrived } ?: return@LaunchedEffect
        val row = rows.getOrNull(match.row) ?: return@LaunchedEffect
        viewModel.hasArrived = true
        viewModel.player.startAt(row.startOf(match.start))
        follower.jumpTo(match.row)
    }
    LaunchedEffect(matches, finding.chosen) {
        val match = matches.getOrNull(finding.chosen) ?: return@LaunchedEffect
        follower.stop()
        follower.jumpTo(match.row)
    }
    return finding
}
