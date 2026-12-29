package app.malgyeol.core.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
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

// 먹색과 회색만 쓰고, 색은 주홍 하나다(화자를 가르는 색은 전사 글에만 따로 있다). 주홍은 「지금 녹음 중」과 「지금 재생 위치」에만 쓴다.
// Material 역할로는 tertiary 가 그 자리다. 글자 대비는 두 모드 모두 4.5:1 을 넘긴다.

internal val LightColors = lightColorScheme(
    primary = Color(0xFF1B1C1E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE2E2DF),
    onPrimaryContainer = Color(0xFF1B1C1E),
    secondary = Color(0xFF5F6266),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2E2DF),
    onSecondaryContainer = Color(0xFF1B1C1E),
    tertiary = Color(0xFFC73C18),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE2D9),
    onTertiaryContainer = Color(0xFF5C1804),
    background = Color(0xFFF3F3F1),
    onBackground = Color(0xFF1B1C1E),
    surface = Color(0xFFF3F3F1),
    onSurface = Color(0xFF1B1C1E),
    surfaceVariant = Color(0xFFE2E2DF),
    onSurfaceVariant = Color(0xFF5F6266),
    surfaceTint = Color(0xFF1B1C1E),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFBFBFA),
    surfaceContainer = Color(0xFFF7F7F5),
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFE9E9E6),
    inverseSurface = Color(0xFF2D2F33),
    inverseOnSurface = Color(0xFFEDEDEA),
    inversePrimary = Color(0xFFFF7A57),
    outline = Color(0xFF85888D),
    outlineVariant = Color(0xFFDCDCD8),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFFEDEDEA),
    onPrimary = Color(0xFF1B1C1E),
    primaryContainer = Color(0xFF34363A),
    onPrimaryContainer = Color(0xFFEDEDEA),
    secondary = Color(0xFFA3A6AB),
    onSecondary = Color(0xFF1B1C1E),
    secondaryContainer = Color(0xFF34363A),
    onSecondaryContainer = Color(0xFFEDEDEA),
    tertiary = Color(0xFFFF7A57),
    onTertiary = Color(0xFF2A0E05),
    tertiaryContainer = Color(0xFF4A1A0B),
    onTertiaryContainer = Color(0xFFFFDACE),
    background = Color.Black,
    onBackground = Color(0xFFEDEDEA),
    surface = Color.Black,
    onSurface = Color(0xFFEDEDEA),
    surfaceVariant = Color(0xFF2A2C2F),
    onSurfaceVariant = Color(0xFFA3A6AB),
    surfaceTint = Color(0xFFEDEDEA),
    surfaceContainerLowest = Color(0xFF1A1B1D),
    surfaceContainerLow = Color(0xFF1A1B1D),
    surfaceContainer = Color(0xFF1A1B1D),
    surfaceContainerHigh = Color(0xFF232528),
    surfaceContainerHighest = Color(0xFF2D2F33),
    inverseSurface = Color(0xFFEDEDEA),
    inverseOnSurface = Color(0xFF1B1C1E),
    inversePrimary = Color(0xFFC73C18),
    outline = Color(0xFF7C7F84),
    outlineVariant = Color(0xFF34363A),
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

/** 「녹/음은」처럼 낱말 가운데에서 줄이 바뀌지 않게 한다. 글의 언어를 알아야 걸리므로 언어와 함께 쓴다. */
private val WordWise = LineBreak.Paragraph.copy(wordBreak = LineBreak.WordBreak.Phrase)

// 글꼴은 기기의 것을 그대로 쓴다. One UI 의 한글 글꼴과 사용자가 고른 글꼴 크기를 따르기 위해서다.
private fun typography(language: LocaleList) = Typography().run {
    copy(
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.SemiBold),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.Medium, fontSize = 17.sp, letterSpacing = 0.sp),
        bodyLarge = bodyLarge.copy(letterSpacing = 0.sp, lineBreak = WordWise, localeList = language),
        bodyMedium = bodyMedium.copy(letterSpacing = 0.sp, lineBreak = WordWise, localeList = language),
        labelLarge = labelLarge.copy(letterSpacing = 0.sp),
    )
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
    MaterialTheme(
        colorScheme = if (isDark) DarkColors else LightColors,
        shapes = AppShapes,
        typography = remember(language) { typography(LocaleList(language)) },
        content = content,
    )
}
