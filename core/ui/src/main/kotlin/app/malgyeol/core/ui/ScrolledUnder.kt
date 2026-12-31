package app.malgyeol.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp

/** 위쪽 막대를 감싼다. 글이 막대 밑으로 지나가는 동안에만 아래에 선을 그어 어디서 잘리는지 알린다. */
@Composable
fun ScrolledUnder(isUnder: Boolean, bar: @Composable () -> Unit) {
    val alpha by animateFloatAsState(if (isUnder) 1f else 0f, label = "scrolledUnder")
    val color = MaterialTheme.colorScheme.outlineVariant
    Box(
        Modifier.drawWithContent {
            drawContent()
            val width = 1.dp.toPx()
            drawLine(color, Offset(0f, size.height - width / 2), Offset(size.width, size.height - width / 2), width, alpha = alpha)
        },
    ) { bar() }
}
