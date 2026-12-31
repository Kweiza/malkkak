package app.malgyeol.core.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 얼마나 했는지 보이는 가는 막대. [fraction] 이 null 이면 끝을 아직 모른다. */
@Composable
fun ProgressLine(fraction: Float?, modifier: Modifier = Modifier) {
    val line = modifier.fillMaxWidth().height(4.dp)
    val track = MaterialTheme.colorScheme.surfaceVariant
    if (fraction == null) {
        LinearProgressIndicator(line, trackColor = track)
    } else {
        LinearProgressIndicator({ fraction }, line, trackColor = track, gapSize = 0.dp, drawStopIndicator = {})
    }
}
