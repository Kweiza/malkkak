package app.malgyeol.core.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** [BottomSheet] 와 대화창 안의 좌우 여백. */
val SheetPadding = 24.dp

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
    ModalBottomSheet(
        onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = DIM),
        dragHandle = { SheetHandle() },
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = SheetPadding, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            action?.invoke()
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp), content = content)
    }
}

@Composable
private fun SheetHandle() {
    Box(
        Modifier.padding(top = 12.dp, bottom = 4.dp).size(width = 36.dp, height = 4.dp)
            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), CircleShape),
    )
}

/** 창 안에서 누르면 일이 일어나는 한 줄. 여러 줄 가운데 하나라도 [icon] 이 있으면 모두 단다. */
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
            .clickable(role = Role.Button, onClick = onClick)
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
