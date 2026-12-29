package app.malgyeol.core.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * 엄지가 닿는 자리에 떠 있는 막대. 가운데에 그 화면의 가장 큰일 하나를, 양옆에 그다음으로 잦은 일을 하나씩 둔다.
 *
 * 폭은 화면을 다 쓴다. 좁게 두면 밑으로 지나가는 글이 양옆에 토막토막 비어져 나온다.
 *
 * 목록은 막대 밑으로 끝까지 지나간다. 목록의 아래 여백은 [DockSpace] 만큼 더 둔다.
 */
@Composable
fun Dock(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Surface(
        modifier.widthIn(max = MaxWidth).fillMaxWidth(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.floating,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 8.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp).height(DockHeight),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/**
 * 막대의 양옆 단추. 그림 밑에 하는 일을 적는다.
 *
 * @param label 가운데 단추에 자리를 내주어야 하면 null 로 두어 그림만 남긴다
 * @param description 화면 읽기가 읽는 말. 자리가 좁아 줄인 [label] 을 풀어 적는다
 */
@Composable
fun DockButton(@DrawableRes icon: Int, label: String?, description: String, onClick: () -> Unit) {
    Column(
        Modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .sizeIn(minWidth = 64.dp, minHeight = 56.dp)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(icon), contentDescription = null)
        if (label != null) Text(label, Modifier.clearAndSetSemantics {}, maxLines = 1, style = MaterialTheme.typography.labelMedium)
    }
}

private val DockHeight = 80.dp

/** 가로로 눕히거나 큰 화면에서 양옆 단추가 엄지에서 멀어지지 않게 한다. */
private val MaxWidth = 440.dp

/** 목록의 마지막 줄이 막대에 가리지 않으려면 비워야 하는 높이. */
val DockSpace = DockHeight + 40.dp
