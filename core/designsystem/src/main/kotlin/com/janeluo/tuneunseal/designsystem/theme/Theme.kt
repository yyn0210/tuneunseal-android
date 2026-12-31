package com.janeluo.tuneunseal.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// M1-0 design baseline tokens (PRODUCT-132): dark brand accent #FF3B5C,
// light brand accent #087A4E. No dynamic color scheme on purpose.

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFF3B5C),
    onPrimary = Color(0xFF2B0009),
    primaryContainer = Color(0xFF6B1226),
    onPrimaryContainer = Color(0xFFFFD9DF),
    secondary = Color(0xFFFFB1BE),
    onSecondary = Color(0xFF470013),
    secondaryContainer = Color(0xFF611A2B),
    onSecondaryContainer = Color(0xFFFFD9DF),
    tertiary = Color(0xFFA8C7FA),
    onTertiary = Color(0xFF00315E),
    tertiaryContainer = Color(0xFF0B467C),
    onTertiaryContainer = Color(0xFFD3E4FF),
    background = Color(0xFF121214),
    onBackground = Color(0xFFF2F2F4),
    surface = Color(0xFF1B1B1F),
    onSurface = Color(0xFFF2F2F4),
    surfaceVariant = Color(0xFF2A2A30),
    onSurfaceVariant = Color(0xFFC7C7D0),
    surfaceContainerLowest = Color(0xFF0D0D0F),
    surfaceContainerLow = Color(0xFF17171A),
    surfaceContainer = Color(0xFF1B1B1F),
    surfaceContainerHigh = Color(0xFF242429),
    surfaceContainerHighest = Color(0xFF2E2E34),
    outline = Color(0xFF8E8E9A),
    outlineVariant = Color(0xFF44444D),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFE6E6EA),
    inverseOnSurface = Color(0xFF1B1B1F),
    inversePrimary = Color(0xFFA80F2F),
    scrim = Color(0xFF000000),
    surfaceTint = Color(0xFFFF3B5C),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF087A4E),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFB7F2D2),
    onPrimaryContainer = Color(0xFF002113),
    secondary = Color(0xFF1F6B50),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCDEFE0),
    onSecondaryContainer = Color(0xFF00201A),
    tertiary = Color(0xFF2F5F8F),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD4E3FF),
    onTertiaryContainer = Color(0xFF001C38),
    background = Color(0xFFF7F8F7),
    onBackground = Color(0xFF1A1C1B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1A1C1B),
    surfaceVariant = Color(0xFFE7ECE8),
    onSurfaceVariant = Color(0xFF434A46),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F5F3),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFECEFED),
    surfaceContainerHighest = Color(0xFFE6E9E7),
    outline = Color(0xFF6F7A74),
    outlineVariant = Color(0xFFC3CBC6),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    inverseSurface = Color(0xFF2F312F),
    inverseOnSurface = Color(0xFFF0F1EF),
    inversePrimary = Color(0xFF7DDBAE),
    scrim = Color(0xFF000000),
    surfaceTint = Color(0xFF087A4E),
)

@Immutable
data class TuneUnsealExtendedColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

private val DarkExtended = TuneUnsealExtendedColors(
    success = Color(0xFF6EE7A0),
    onSuccess = Color(0xFF00391D),
    successContainer = Color(0xFF0E3B26),
    onSuccessContainer = Color(0xFFB9F5D1),
    warning = Color(0xFFF2C14E),
    onWarning = Color(0xFF3A2E00),
    warningContainer = Color(0xFF4A3A00),
    onWarningContainer = Color(0xFFFFE7A3),
)

private val LightExtended = TuneUnsealExtendedColors(
    success = Color(0xFF0B6B3A),
    onSuccess = Color(0xFFFFFFFF),
    successContainer = Color(0xFFC8F2DF),
    onSuccessContainer = Color(0xFF00210F),
    warning = Color(0xFF7A5300),
    onWarning = Color(0xFFFFFFFF),
    warningContainer = Color(0xFFFFE7A3),
    onWarningContainer = Color(0xFF2B1F00),
)

val LocalTuneUnsealColors = staticCompositionLocalOf { DarkExtended }

object TuneUnsealThemeExt {
    val colors: TuneUnsealExtendedColors
        @Composable get() = LocalTuneUnsealColors.current
}

private val Sans = FontFamily.Default

val TuneUnsealTypography = Typography(
    headlineLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 40.sp, letterSpacing = 0.sp),
    headlineMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 36.sp, letterSpacing = 0.sp),
    headlineSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 32.sp, letterSpacing = 0.sp),
    titleLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = 0.sp),
    titleMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.sp),
    titleSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
    bodyLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.sp),
    bodyMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
    bodySmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp),
    labelLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
    labelMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp),
    labelSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp),
)

/** Reserved lyric typography tokens (M3 uses them; M1 does not render lyrics pages). */
object TuneUnsealLyricTypography {
    val lyricLine = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 22.sp, lineHeight = 34.sp)
    val lyricActive = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 42.sp)
    val lyricOffset = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")
}

val TabularNumberStyle: TextStyle
    get() = TuneUnsealTypography.labelMedium.copy(fontFeatureSettings = "tnum")

object TuneUnsealDimens {
    val space2 = 2.dp
    val space4 = 4.dp
    val space8 = 8.dp
    val space12 = 12.dp
    val space16 = 16.dp
    val space20 = 20.dp
    val space24 = 24.dp
    val space32 = 32.dp
    val screenPaddingCompact = 16.dp
    val screenPaddingMedium = 24.dp
    val contentMaxWidth = 840.dp
    val formMaxWidth = 640.dp
    val topAppBarHeight = 64.dp
    val miniPlayerHeight = 64.dp
    val minTouchTarget = 48.dp
    val trackRowMinHeight = 72.dp
    val coverList = 48.dp
    val coverDetail = 160.dp
    val avatarDetail = 96.dp
    val searchFieldHeight = 56.dp
    val fabHeight = 56.dp
    val playlistPaneWidth = 320.dp
}

val TuneUnsealShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun TuneUnsealTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColors else LightColors
    val extended = if (darkTheme) DarkExtended else LightExtended
    CompositionLocalProvider(LocalTuneUnsealColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = TuneUnsealTypography,
            shapes = TuneUnsealShapes,
            content = content,
        )
    }
}
