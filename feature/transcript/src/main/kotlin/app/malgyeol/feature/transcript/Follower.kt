package app.malgyeol.feature.transcript

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.getSystemService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance

/**
 * 들리는 낱말이 화면의 읽기 편한 높이에 있도록 목록을 옮긴다.
 *
 * 사용자가 목록을 손으로 밀면 멈춘다. 다른 곳을 읽는 사람을 끌고 가지 않는다.
 *
 * @param firstRow 목록에서 전사의 첫 칸이 몇 번째 항목인가.
 */
internal class Follower(
    private val list: LazyListState,
    private val firstRow: Int,
    /** 화면 낭독을 쓰는 사람은 목록이 저절로 움직이면 읽던 자리를 잃는다. 스스로 켤 때만 따라간다. */
    private val isScreenReaderOn: Boolean,
    isOn: MutableState<Boolean>,
) {
    var isOn: Boolean by isOn
        private set

    /** 목록이 놓인 자리. 줄이 화면 어디에 있는지 잴 기준이다. */
    var viewport: LayoutCoordinates? = null

    fun start() {
        isOn = true
    }

    /** 사용자가 들을 자리를 새로 골랐다. */
    fun resume() {
        if (!isScreenReaderOn) isOn = true
    }

    fun stop() {
        isOn = false
    }

    /** 칸이 화면에 없으면 바로 그 칸으로 간다. 있으면 [keepVisible] 이 맡는다. */
    suspend fun reach(row: Int) {
        if (isOn && list.layoutInfo.visibleItemsInfo.none { it.index == firstRow + row }) jumpTo(row)
    }

    suspend fun jumpTo(row: Int) = scrolling {
        val height = list.layoutInfo.viewportSize.height
        list.scrollToItem(firstRow + row, -(height * RESTING_HEIGHT).toInt())
    }

    /** [text] 안의 [top]..[bottom] 이 읽기 편한 띠를 벗어났으면 띠의 위쪽으로 옮긴다. */
    suspend fun keepVisible(text: LayoutCoordinates, top: Float, bottom: Float) {
        val frame = viewport?.takeIf { it.isAttached } ?: return
        if (!isOn || !text.isAttached) return
        val height = frame.size.height
        val y = frame.localPositionOf(text, Offset(0f, top)).y
        if (y >= height * BAND_TOP && y + (bottom - top) <= height * BAND_BOTTOM) return
        scrolling { list.animateScrollBy(y - height * RESTING_HEIGHT) }
    }

    /** 옮기는 도중에 사용자가 목록을 밀면 취소 예외가 나온다. 이 옮기기만 그만두고 따라가는 일은 이어 간다. */
    private suspend fun scrolling(scroll: suspend () -> Unit) {
        try {
            scroll()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
    }

    private companion object {
        const val BAND_TOP = 0.05f
        const val BAND_BOTTOM = 0.7f
        const val RESTING_HEIGHT = 0.25f
    }
}

@Composable
internal fun rememberFollower(list: LazyListState, firstRow: Int, playing: State<PlayingPlace?>): Follower {
    val context = LocalContext.current
    val isScreenReaderOn = remember(context) { context.getSystemService<AccessibilityManager>()?.isTouchExplorationEnabled == true }
    val isOn = rememberSaveable { mutableStateOf(!isScreenReaderOn) }
    val follower = remember(list, firstRow) { Follower(list, firstRow, isScreenReaderOn, isOn) }
    LaunchedEffect(follower) {
        list.interactionSource.interactions.filterIsInstance<DragInteraction.Start>().collect { follower.stop() }
    }
    LaunchedEffect(follower, playing) {
        snapshotFlow { playing.value?.row?.takeIf { follower.isOn } }.distinctUntilChanged().collect { if (it != null) follower.reach(it) }
    }
    return follower
}
