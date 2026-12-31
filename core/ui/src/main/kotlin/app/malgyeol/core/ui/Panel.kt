package app.malgyeol.core.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 화면 좌우 여백. */
val ScreenPadding = 16.dp

/** [Panel] 안에서 글이 시작하는 자리. */
val PanelPadding = 20.dp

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

/**
 * 지연 목록의 한 줄. 이어 놓으면 [Panel] 하나로 보인다.
 *
 * @param hasDivider 아래에 다음 줄과 가르는 선을 긋는다. 마지막 줄에는 긋지 않는다.
 */
@Composable
fun PanelSlice(
    isFirst: Boolean,
    isLast: Boolean,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.panel,
    hasDivider: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier.fillMaxWidth(), shape = panelSliceShape(isFirst, isLast), color = color) {
        Column {
            content()
            if (hasDivider && !isLast) PanelDivider()
        }
    }
}

/** 처음과 끝 줄만 모서리가 둥글다. */
@Composable
private fun panelSliceShape(isFirst: Boolean, isLast: Boolean): Shape {
    val large = MaterialTheme.shapes.large
    val square = CornerSize(0.dp)
    return RoundedCornerShape(
        topStart = if (isFirst) large.topStart else square,
        topEnd = if (isFirst) large.topEnd else square,
        bottomEnd = if (isLast) large.bottomEnd else square,
        bottomStart = if (isLast) large.bottomStart else square,
    )
}

/** [Panel] 안의 줄 사이. 글이 시작하는 자리부터 긋는다. */
@Composable
fun PanelDivider() {
    HorizontalDivider(Modifier.padding(horizontal = PanelPadding), color = MaterialTheme.colorScheme.outlineVariant)
}

/** 묶음의 이름. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, inset: Dp = PanelPadding) {
    Text(
        text,
        modifier.fillMaxWidth().padding(start = inset, top = 20.dp, end = inset, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 이름과 값 한 줄. [inset] 은 담은 것의 좌우 여백이다. */
@Composable
fun ValueRow(label: String, value: String, inset: Dp = PanelPadding) {
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = inset, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            label, Modifier.weight(0.42f),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, Modifier.weight(0.58f), style = MaterialTheme.typography.bodyMedium.tabular)
    }
}

/** [Panel] 밖에 두는 설명. */
@Composable
fun Note(text: String) {
    Text(
        text,
        Modifier.padding(horizontal = PanelPadding, vertical = 12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 제목, 설명, 스위치 한 줄. 줄 전체가 눌린다. */
@Composable
fun SwitchRow(title: String, description: String, isOn: Boolean, onChange: (Boolean) -> Unit) =
    SwitchRow(title, description, isOn, PanelPadding, onChange)

/** @param inset 글이 시작하는 자리. 이미 여백을 준 자리 안에서는 0 을 준다. */
@Composable
fun SwitchRow(title: String, description: String, isOn: Boolean, inset: Dp, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = isOn, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 72.dp)
            .padding(horizontal = inset, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TitleAndDescription(title, description, Modifier.weight(1f))
        Switch(checked = isOn, onCheckedChange = null, colors = switchColors())
    }
}

/** 꺼졌을 때도 켜졌을 때와 같은 꼴이고 색만 옅다. Material 기본의 굵은 테두리는 쓰지 않는다. */
@Composable
private fun switchColors(): SwitchColors {
    val colors = MaterialTheme.colorScheme
    return SwitchDefaults.colors(
        uncheckedThumbColor = colors.panel,
        uncheckedTrackColor = colors.outline,
        uncheckedBorderColor = Color.Transparent,
    )
}

/** 두셋 가운데 하나를 고른다. 고른 칸이 바탕 위로 떠오른다. */
@Composable
fun <T> ChoiceRow(
    options: List<T>,
    chosen: T,
    label: @Composable (T) -> String,
    onChoose: (T) -> Unit,
    isEnabled: (T) -> Boolean = { true },
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .background(colors.surfaceContainerHighest, CircleShape)
            .padding(4.dp)
            .selectableGroup(),
    ) {
        for (option in options) {
            val isChosen = option == chosen
            val enabled = isEnabled(option)
            val lift by animateDpAsState(if (isChosen) 2.dp else 0.dp, label = "choiceLift")
            val fill by animateColorAsState(if (isChosen) colors.chosen else colors.surfaceContainerHighest, label = "choice")
            val text by animateColorAsState(
                when {
                    !enabled -> colors.onSurface.copy(alpha = DISABLED_ALPHA)
                    isChosen -> colors.onSurface
                    else -> colors.onSurfaceVariant
                },
                label = "choiceText",
            )
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = 48.dp)
                    .shadow(lift, CircleShape, clip = true)
                    .drawBehind { drawRect(fill) }
                    .selectable(isChosen, enabled, Role.RadioButton) { onChoose(option) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label(option), color = text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            }
        }
    }
}

/**
 * 여럿 가운데 하나를 고르는 목록의 한 줄. 줄 전체가 눌린다. 목록에는 `selectableGroup` 을 붙인다.
 *
 * @param inset 글이 시작하는 자리. 대화창과 시트 안에서는 [SheetPadding] 을 준다.
 */
@Composable
fun RadioRow(
    title: String,
    description: String?,
    isSelected: Boolean,
    isEnabled: Boolean = true,
    inset: Dp = PanelPadding,
    onSelect: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(isSelected, enabled = isEnabled, role = Role.RadioButton, onClick = onSelect)
            .alpha(if (isEnabled) 1f else DISABLED_ALPHA)
            .heightIn(min = 56.dp)
            .padding(horizontal = inset, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RadioButton(isSelected, onClick = null, enabled = isEnabled)
        TitleAndDescription(title, description, Modifier.weight(1f))
    }
}

/** 누르면 다른 화면이나 창이 열리는 한 줄. 그 자리에서 끝나는 일이면 [description] 에 어떻게 되었는지 적는다. */
@Composable
fun LinkRow(title: String, description: String?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 72.dp)
            .padding(horizontal = PanelPadding, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { TitleAndDescription(title, description) }
}

/** Material 이 정한, 쓸 수 없는 것의 흐림. */
private const val DISABLED_ALPHA = 0.38f

/** @param titleColor 실패처럼 눈에 띄어야 하는 제목에만 준다. */
@Composable
fun TitleAndDescription(title: String, description: String?, modifier: Modifier = Modifier, titleColor: Color = Color.Unspecified) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, color = titleColor, style = MaterialTheme.typography.titleMedium)
        if (description != null) {
            Text(
                description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
