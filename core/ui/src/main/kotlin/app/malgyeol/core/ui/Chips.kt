package app.malgyeol.core.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 나란히 놓인 여럿 가운데 하나를 고르는 칩. 고른 것은 먹색으로 채운다. */
@Composable
fun ChoiceChip(text: String, isChosen: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    FilterChip(
        isChosen, onClick,
        label = { ChipText(text) },
        modifier = ChipHeight,
        shape = CircleShape,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = colors.panel,
            labelColor = colors.onSurfaceVariant,
            selectedContainerColor = colors.primary,
            selectedLabelColor = colors.onPrimary,
        ),
        border = null,
    )
}

/** 누르면 창이나 화면이 열리는 칩. */
@Composable
fun ActionChip(text: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    AssistChip(
        onClick,
        label = { ChipText(text) },
        modifier = ChipHeight,
        shape = CircleShape,
        colors = AssistChipDefaults.assistChipColors(containerColor = colors.panel, labelColor = colors.onSurface),
        border = null,
    )
}

private val ChipHeight = Modifier.heightIn(min = 36.dp)

@Composable
private fun ChipText(text: String) = Text(text, Modifier.padding(horizontal = 4.dp, vertical = 6.dp))
