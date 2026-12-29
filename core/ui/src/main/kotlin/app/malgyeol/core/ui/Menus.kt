package app.malgyeol.core.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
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

/** @param isChosen 여럿 가운데 하나를 고르는 창에서만 준다. 고른 것에 표시가 붙는다. */
@Composable
fun MenuItem(
    text: String,
    onClick: () -> Unit,
    @DrawableRes icon: Int? = null,
    isChosen: Boolean? = null,
    isDestructive: Boolean = false,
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
    )
}
