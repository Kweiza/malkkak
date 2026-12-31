package app.malgyeol.core.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope

/** 가운데 선에서 위아래로 뻗는 막대 하나. 소리가 없어도 점은 남아 시간이 흐른 것이 보인다. */
fun DrawScope.drawWaveformBar(centerX: Float, height: Float, width: Float, color: Color) {
    val barHeight = (height.coerceIn(0f, 1f) * size.height).coerceAtLeast(width)
    drawRoundRect(
        color = color,
        topLeft = Offset(centerX - width / 2, (size.height - barHeight) / 2),
        size = Size(width, barHeight),
        cornerRadius = CornerRadius(width / 2),
    )
}

/** 칸 수를 화면에 들어갈 막대 수로 줄인다. 합쳐지는 칸에서는 가장 큰 값을 남겨 짧은 말소리가 사라지지 않게 한다. */
fun FloatArray.resampleWaveform(count: Int): FloatArray {
    if (isEmpty() || count <= 0) return FloatArray(0)
    if (count >= size) return this
    return FloatArray(count) { i ->
        val from = (i.toLong() * size / count).toInt()
        val to = ((i + 1L) * size / count).toInt()
        var peak = 0f
        for (j in from until to) peak = maxOf(peak, this[j])
        peak
    }
}
