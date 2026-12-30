package app.malgyeol.core.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** [BottomSheet] 와 대화창 안의 좌우 여백. */
val SheetPadding = 24.dp

/** 시트를 내린다. 앞의 일은 바로, 뒤의 일은 다 내려간 뒤에 한다. */
private typealias SheetExit = (first: () -> Unit, act: () -> Unit) -> Unit

private val LocalSheetExit = staticCompositionLocalOf<SheetExit> { { first, act -> first(); act() } }

/**
 * 시트 안의 단추가 할 일. 시트가 다 내려간 뒤에 한다. 바로 하면 시트가 움직임 없이 사라진다.
 *
 * @param first 기다리지 않고 바로 할 일. 사용자가 고른 값을 저장하는 일은 여기에 둔다. 내려가는 사이에 앱을 떠나도 잃지 않는다.
 *   쓴 글을 저장하는 시트는 [Saving] 으로 다 적은 뒤에 내린다.
 */
@Composable
fun afterSheet(first: () -> Unit = {}, act: () -> Unit): () -> Unit {
    val exit = LocalSheetExit.current
    return { exit(first, act) }
}

/**
 * 아래에서 올라오는 창. 글자를 크게 해도 끝까지 볼 수 있게 안에서 밀린다.
 *
 * @param action 제목 오른쪽의 단추 하나. 창 전체에 거는 일만 둔다.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BottomSheet(
    title: String,
    onDismiss: () -> Unit,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val exit = remember(state) {
        var isLeaving = false
        { first: () -> Unit, act: () -> Unit ->
            if (!isLeaving) {
                isLeaving = true
                first()
                // 내려가는 도중에 손으로 잡아도 누른 일은 한다.
                scope.launch { state.hide() }.invokeOnCompletion { isLeaving = false; act() }
            }
        }
    }
    var hasFocus by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismiss,
        sheetState = state,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = DIM),
        dragHandle = { SheetHandle() },
        // 자판은 [AppDialog] 처럼 이 창의 칸에 글을 적을 때만 피한다.
        contentWindowInsets = {
            if (hasFocus) BottomSheetDefaults.modalWindowInsets
            else WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Vertical)
        },
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = SheetPadding, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            action?.invoke()
        }
        CompositionLocalProvider(LocalSheetExit provides exit) {
            Column(
                Modifier.onFocusChanged { hasFocus = it.hasFocus }.verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun SheetHandle() {
    Box(
        Modifier.padding(top = 12.dp, bottom = 4.dp).size(width = 36.dp, height = 4.dp)
            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), CircleShape),
    )
}

/** 시트 안에서 누르면 시트가 내려가고 일이 일어나는 한 줄. 여러 줄 가운데 하나라도 [icon] 이 있으면 모두 단다. */
@Composable
fun ActionRow(
    text: String,
    onClick: () -> Unit,
    description: String? = null,
    @DrawableRes icon: Int? = null,
    isDestructive: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val tint: Color = if (isDestructive) colors.error else colors.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = afterSheet(act = onClick))
            .heightIn(min = 56.dp)
            .padding(horizontal = SheetPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (icon != null) Icon(painterResource(icon), contentDescription = null, tint = if (isDestructive) tint else colors.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyLarge, color = tint)
            if (description != null) {
                Text(description, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
    }
}
