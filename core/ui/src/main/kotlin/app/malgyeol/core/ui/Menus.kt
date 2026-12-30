package app.malgyeol.core.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** 단추에 붙어 열리는 작은 창. */
@Composable
fun AppMenu(isOpen: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(
        isOpen, onDismiss,
        Modifier.widthIn(min = 184.dp),
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        content = content,
    )
}

data class MenuAction(@DrawableRes val icon: Int, val text: String, val onClick: () -> Unit)

/** 녹음 하나에 붙는 「더 보기」 단추. 목록에서는 줄마다 같은 단추가 있어, 무엇의 메뉴인지 [title] 로 읽어 준다. */
@Composable
fun MoreMenu(title: String, actions: List<MenuAction>, modifier: Modifier = Modifier) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    Box(modifier) {
        val open = stringResource(R.string.ui_more_open, title)
        IconButton(onClick = { isOpen = true }, Modifier.semantics { onClick(open, action = null) }) {
            Icon(painterResource(R.drawable.ic_more), stringResource(R.string.ui_more), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AppMenu(isOpen, onDismiss = { isOpen = false }) {
            actions.forEach { MenuItem(it.text, onClick = { isOpen = false; it.onClick() }, icon = it.icon) }
        }
    }
}

/** @param isChosen 여럿 가운데 하나를 고르는 창에서만 준다. 고른 것에 표시가 붙는다. */
@Composable
fun MenuItem(
    text: String,
    onClick: () -> Unit,
    @DrawableRes icon: Int? = null,
    isChosen: Boolean? = null,
    isDestructive: Boolean = false,
    isEnabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    DropdownMenuItem(
        text = { Text(text, style = MaterialTheme.typography.bodyLarge) },
        onClick = onClick,
        modifier = if (isChosen == null) Modifier else Modifier.semantics { selected = isChosen },
        leadingIcon = icon?.let { { Icon(painterResource(it), contentDescription = null) } },
        trailingIcon = if (isChosen == true) {
            { Icon(painterResource(R.drawable.ic_check), contentDescription = null) }
        } else {
            null
        },
        colors = MenuDefaults.itemColors(
            textColor = if (isDestructive) colors.error else colors.onSurface,
            leadingIconColor = if (isDestructive) colors.error else colors.onSurfaceVariant,
        ),
        enabled = isEnabled,
    )
}
