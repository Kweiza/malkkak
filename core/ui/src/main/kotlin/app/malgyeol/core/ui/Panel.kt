package app.malgyeol.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** 화면 좌우 여백. */
val ScreenPadding = 16.dp

/** 관련된 줄을 하나로 묶는 둥근 바탕. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.panel,
    ) {
        Column(content = content)
    }
}

/** 지연 목록의 줄마다 [Panel] 의 한 조각을 그린다. 처음과 끝 줄만 모서리가 둥글다. */
@Composable
fun panelSliceShape(isFirst: Boolean, isLast: Boolean): Shape {
    val large = MaterialTheme.shapes.large
    val square = CornerSize(0.dp)
    return RoundedCornerShape(
        topStart = if (isFirst) large.topStart else square,
        topEnd = if (isFirst) large.topEnd else square,
        bottomEnd = if (isLast) large.bottomEnd else square,
        bottomStart = if (isLast) large.bottomStart else square,
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier
            .padding(start = 8.dp, top = 20.dp, bottom = 8.dp)
            .semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** [Panel] 밖에 두는 설명. */
@Composable
fun Note(text: String) {
    Text(
        text,
        Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 제목, 설명, 스위치 한 줄. 줄 전체가 눌린다. */
@Composable
fun SwitchRow(title: String, description: String, isOn: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = isOn, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 72.dp)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TitleAndDescription(title, description, Modifier.weight(1f))
        Switch(checked = isOn, onCheckedChange = null)
    }
}

/** 여럿 가운데 하나를 고르는 목록의 한 줄. 줄 전체가 눌린다. 목록에는 `selectableGroup` 을 붙인다. */
@Composable
fun RadioRow(title: String, description: String?, isSelected: Boolean, isEnabled: Boolean = true, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(isSelected, enabled = isEnabled, role = Role.RadioButton, onClick = onSelect)
            .alpha(if (isEnabled) 1f else DISABLED_ALPHA)
            .heightIn(min = 64.dp)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RadioButton(isSelected, onClick = null, enabled = isEnabled)
        TitleAndDescription(title, description, Modifier.weight(1f))
    }
}

/** Material 이 정한, 쓸 수 없는 것의 흐림. */
private const val DISABLED_ALPHA = 0.38f

/** 두셋 가운데 하나를 고른다. */
@Composable
fun <T> ChoiceRow(
    options: List<T>,
    chosen: T,
    label: @Composable (T) -> String,
    onChoose: (T) -> Unit,
    isEnabled: (T) -> Boolean = { true },
) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, option ->
            SegmentedButton(
                selected = option == chosen,
                onClick = { onChoose(option) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                enabled = isEnabled(option),
            ) { Text(label(option)) }
        }
    }
}

@Composable
fun TitleAndDescription(title: String, description: String?, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (description != null) {
            Text(
                description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
