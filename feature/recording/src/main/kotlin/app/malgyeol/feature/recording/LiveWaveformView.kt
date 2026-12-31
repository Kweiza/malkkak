package app.malgyeol.feature.recording

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import app.malgyeol.core.audio.capture.CaptureMeter
import app.malgyeol.core.database.model.Marker
import app.malgyeol.core.ui.drawWaveformBar

@Composable
internal fun LiveWaveform(meter: CaptureMeter, markers: List<Marker>, isRunning: Boolean, modifier: Modifier) {
    val barColor = MaterialTheme.colorScheme.onSurface
    // 주홍은 지금 녹음 중이라는 뜻이다. 멈추면 물러난다.
    val cursor = if (isRunning) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.outline
    // 새 칸은 0.1초마다 온다. 그 사이를 한 칸만큼 미끄러뜨려 끊겨 보이지 않게 한다.
    val slide = remember { Animatable(0f) }
    LaunchedEffect(meter.elapsedMillis, isRunning) {
        if (!isRunning) return@LaunchedEffect slide.snapTo(0f)
        slide.snapTo(1f)
        slide.animateTo(0f, tween(CaptureMeter.WAVEFORM_BIN_MILLIS, easing = LinearEasing))
    }
    Canvas(modifier.clearAndSetSemantics {}) {
        val barWidth = 3.dp.toPx()
        val step = 5.dp.toPx()
        val playhead = size.width - 24.dp.toPx()
        val offset = slide.value * step
        for (age in meter.waveform.indices) {
            val x = playhead - age * step + offset
            if (x < -barWidth) break
            if (x > playhead) continue
            drawWaveformBar(x, meter.waveform[meter.waveform.lastIndex - age], barWidth, barColor)
        }
        for (marker in markers) {
            val age = (meter.elapsedMillis - marker.positionMillis).toFloat() / CaptureMeter.WAVEFORM_BIN_MILLIS
            val x = playhead - age * step + offset
            if (x in 0f..playhead) drawCircle(barColor, radius = 4.dp.toPx(), center = Offset(x, 6.dp.toPx()))
        }
        drawLine(cursor, Offset(playhead, 0f), Offset(playhead, size.height), strokeWidth = 2.dp.toPx())
    }
}
