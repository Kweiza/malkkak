package app.malgyeol.core.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// 먹색과 찬 회색만 쓰고, 색은 주홍 하나다(화자를 가르는 색은 전사 글에만 따로 있다). 주홍은 「지금 녹음 중」과 「지금 재생 위치」에만 쓴다.
// Material 역할로는 tertiary 가 그 자리다. 값과 쓰임의 정본은 DESIGN.md 이고, 글자 대비는 ColorContrastTest 가 지킨다.

internal val LightColors = lightColorScheme(
    primary = Color(0xFF1A1B1E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE4E5E9),
    onPrimaryContainer = Color(0xFF1A1B1E),
    secondary = Color(0xFF5C5F66),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE4E5E9),
    onSecondaryContainer = Color(0xFF1A1B1E),
    tertiary = Color(0xFFCB3413),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE3DA),
    onTertiaryContainer = Color(0xFF5C1804),
    error = Color(0xFFBF2319),
    onError = Color.White,
    errorContainer = Color(0xFFFBE3E1),
    onErrorContainer = Color(0xFF5F120C),
    background = Color(0xFFF4F4F6),
    onBackground = Color(0xFF1A1B1E),
    surface = Color(0xFFF4F4F6),
    onSurface = Color(0xFF1A1B1E),
    surfaceVariant = Color(0xFFE4E5E9),
    onSurfaceVariant = Color(0xFF5C5F66),
    surfaceTint = Color(0xFF1A1B1E),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFEDEEF1),
    inverseSurface = Color(0xFF2C2E33),
    inverseOnSurface = Color(0xFFF1F1F4),
    inversePrimary = Color(0xFFF1F1F4),
    outline = Color(0xFF868A92),
    outlineVariant = Color(0xFFE4E5E9),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFFF1F1F4),
    onPrimary = Color(0xFF1A1B1E),
    primaryContainer = Color(0xFF36383E),
    onPrimaryContainer = Color(0xFFF1F1F4),
    secondary = Color(0xFFA6A9B0),
    onSecondary = Color(0xFF1A1B1E),
    secondaryContainer = Color(0xFF36383E),
    onSecondaryContainer = Color(0xFFF1F1F4),
    tertiary = Color(0xFFFF6A45),
    onTertiary = Color(0xFF2A0E05),
    tertiaryContainer = Color(0xFF4A1A0B),
    onTertiaryContainer = Color(0xFFFFDACE),
    error = Color(0xFFFF9A8F),
    onError = Color(0xFF3B0A06),
    errorContainer = Color(0xFF4E1712),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color.Black,
    onBackground = Color(0xFFF1F1F4),
    surface = Color.Black,
    onSurface = Color(0xFFF1F1F4),
    surfaceVariant = Color(0xFF2C2E33),
    onSurfaceVariant = Color(0xFFA6A9B0),
    surfaceTint = Color(0xFFF1F1F4),
    surfaceContainerLowest = Color(0xFF18191C),
    surfaceContainerLow = Color(0xFF222327),
    surfaceContainer = Color(0xFF222327),
    surfaceContainerHigh = Color(0xFF222327),
    surfaceContainerHighest = Color(0xFF303238),
    inverseSurface = Color(0xFFF1F1F4),
    inverseOnSurface = Color(0xFF1A1B1E),
    inversePrimary = Color(0xFF1A1B1E),
    outline = Color(0xFF7C7F87),
    outlineVariant = Color(0xFF303238),
)

/**
 * 녹음 단추의 바탕. 두 모드에서 같은 단추로 보이도록 같은 주홍을 쓴다. 위의 글과 그림은 [onRecord].
 *
 * 흰 글이 4.5:1 로 읽히면서 어두운 막대([floating])와도 3:1 로 갈라지는 좁은 자리에서 고른 값이다.
 */
val ColorScheme.record: Color get() = Color(0xFFDB3914)
val ColorScheme.onRecord: Color get() = Color.White

/** 글 위에 떠 있는 막대의 바탕. 어두운 화면에서는 그림자가 안 보여 묶음보다 뚜렷하게 밝아야 한다. */
val ColorScheme.floating: Color get() = if (panel.luminance() < 0.5f) Color(0xFF2A2C31) else surfaceContainerHigh

/** 두셋 가운데 고른 칸. 홈이 파인 바탕([ColorScheme.surfaceContainerHighest]) 위로 떠오른 것처럼 보인다. */
val ColorScheme.chosen: Color get() = if (panel.luminance() < 0.5f) Color(0xFF565A63) else Color.White

/** 눌리는 작은 것은 12, 입력칸과 메뉴는 18, 묶음은 26, 대화창과 시트는 30. 단추와 칩은 양 끝이 반원이다. */
private val AppShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

/** 「녹/음은」처럼 낱말 가운데에서 줄이 바뀌지 않게 한다. 글의 언어를 알아야 걸리므로 언어와 함께 쓴다. */
private val WordWise = LineBreak.Paragraph.copy(wordBreak = LineBreak.WordBreak.Phrase)
private val WordWiseTitle = LineBreak.Heading.copy(wordBreak = LineBreak.WordBreak.Phrase)

// 글꼴은 기기의 것을 그대로 쓴다. One UI 의 한글 글꼴과 사용자가 고른 글꼴 크기를 따르기 위해서다.
// 한글은 획이 빽빽해 Material 기본보다 줄 간격을 넓히고 자간은 넓히지 않는다.
private fun typography(language: LocaleList): Typography {
    fun TextStyle.set(size: Int, line: Int, weight: FontWeight, breaking: LineBreak = WordWiseTitle) = copy(
        fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = 0.sp,
        lineBreak = breaking, localeList = language,
    )
    return Typography().run {
        copy(
            displaySmall = displaySmall.set(32, 42, FontWeight.Bold),
            headlineMedium = headlineMedium.set(28, 38, FontWeight.Bold),
            headlineSmall = headlineSmall.set(22, 30, FontWeight.Bold),
            titleLarge = titleLarge.set(20, 28, FontWeight.SemiBold),
            titleMedium = titleMedium.set(17, 24, FontWeight.Medium),
            titleSmall = titleSmall.set(15, 22, FontWeight.SemiBold),
            bodyLarge = bodyLarge.set(16, 26, FontWeight.Normal, WordWise),
            bodyMedium = bodyMedium.set(14, 20, FontWeight.Normal, WordWise),
            bodySmall = bodySmall.set(13, 18, FontWeight.Normal, WordWise),
            labelLarge = labelLarge.set(15, 20, FontWeight.SemiBold),
            labelMedium = labelMedium.set(13, 18, FontWeight.SemiBold),
        )
    }
}

/** 초가 바뀔 때 숫자 폭이 흔들리지 않게 한다. 시계와 재생 위치에 쓴다. */
val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")

// 화자를 가르는 색. 주홍은 재생 자리의 것이라 뺐다. 모델이 가르는 화자가 여덟까지라 여덟 가지다.
private val LightSpeakers = listOf(
    Color(0xFF1F5FBF), Color(0xFF8A5A00), Color(0xFF7A3FB0), Color(0xFF1B7A4B),
    Color(0xFFB0306F), Color(0xFF0B7285), Color(0xFF5C6B00), Color(0xFF4A4FB5),
)
private val DarkSpeakers = listOf(
    Color(0xFF8AB4F8), Color(0xFFE0B55C), Color(0xFFC9A2F2), Color(0xFF7BD3A0),
    Color(0xFFF29AC0), Color(0xFF6FD0DE), Color(0xFFC3CF6B), Color(0xFFABB0FF),
)

/** [number] 번째 화자(1 부터)의 색. 색만으로 가르지 않도록 이름을 늘 함께 적는다. */
fun ColorScheme.speaker(number: Int): Color {
    val colors = if (panel.luminance() < 0.5f) DarkSpeakers else LightSpeakers
    return colors[(number - 1).mod(colors.size)]
}

/** 목록과 묶음이 놓이는 바탕. 라이트에서는 흰색, 다크에서는 검정 위의 짙은 회색이다. */
val ColorScheme.panel: Color get() = surfaceContainerLowest

@Composable
fun MalgyeolTheme(isDark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val language = stringResource(R.string.ui_locale)
    val colors = if (isDark) DarkColors else LightColors
    MaterialTheme(
        colorScheme = colors,
        shapes = AppShapes,
        typography = remember(language) { typography(LocaleList(language)) },
    ) {
        // 고른 글의 바탕을 옅게 두어 그 위의 글이 읽히게 한다.
        val selection = remember(colors) { TextSelectionColors(colors.primary, colors.primary.copy(alpha = 0.16f)) }
        CompositionLocalProvider(LocalTextSelectionColors provides selection, content = content)
    }
}
