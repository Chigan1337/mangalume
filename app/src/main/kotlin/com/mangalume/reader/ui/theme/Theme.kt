package com.mangalume.reader.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** MangaLume brand palette: deep ink, lavender primary, warm amber, mint tertiary. */
object Ml {
    val Ink = Color(0xFF0C0B12)
    val PureBlack = Color(0xFF000000)
    val SurfaceLow = Color(0xFF15131E)
    val Surface = Color(0xFF1A1726)
    val SurfaceHigh = Color(0xFF211D30)
    val SurfaceHighest = Color(0xFF2A2540)
    val SurfaceLowest = Color(0xFF08070D)

    val Lavender = Color(0xFFB79CFF)
    val LavenderDeep = Color(0xFF6A4FD0)
    val LavenderSoft = Color(0xFFE9DEFF)
    val Amber = Color(0xFFFFB86B)
    val AmberSoft = Color(0xFFFFE0BF)
    val Mint = Color(0xFF7DE2C3)
    val MintSoft = Color(0xFFC7F6E7)
    val Rose = Color(0xFFFF6B7A)
    val RoseSoft = Color(0xFFFFD9DD)

    val TextPrimary = Color(0xFFEFEAFF)
    val TextSecondary = Color(0xFFBDB5D4)
    val TextMuted = Color(0xFF8B83A6)
    val Outline = Color(0xFF5B5376)
    val OutlineVariant = Color(0xFF2E2942)

    val ReaderBlack = Color(0xFF050508)
    val OnLavender = Color(0xFF1D0F3E)
    val OnAmber = Color(0xFF3A2200)
    val OnMint = Color(0xFF00382B)
    val OnRose = Color(0xFF3B0710)

    /** Gradient pairs used for generated cover placeholders / monograms. */
    val CoverGradients: List<List<Color>> = listOf(
        listOf(Color(0xFF5B43C7), Color(0xFF231A4A)),
        listOf(Color(0xFFB85C3E), Color(0xFF3A1B2E)),
        listOf(Color(0xFF1F7A6B), Color(0xFF10283A)),
        listOf(Color(0xFF8A3D8F), Color(0xFF2A153D)),
        listOf(Color(0xFF2D5FA8), Color(0xFF161B3D)),
        listOf(Color(0xFFA67A2E), Color(0xFF33220F)),
        listOf(Color(0xFF3F7A4C), Color(0xFF12261F)),
        listOf(Color(0xFF9B3B5C), Color(0xFF301324)),
    )

    fun gradientFor(seed: String): List<Color> {
        val idx = (seed.hashCode() and 0x7fffffff) % CoverGradients.size
        return CoverGradients[idx]
    }
}

private val BaseInkScheme: ColorScheme = darkColorScheme(
    primary = Ml.Lavender,
    onPrimary = Ml.OnLavender,
    primaryContainer = Color(0xFF3A2A72),
    onPrimaryContainer = Ml.LavenderSoft,
    inversePrimary = Ml.LavenderDeep,
    secondary = Ml.Amber,
    onSecondary = Ml.OnAmber,
    secondaryContainer = Color(0xFF4A3014),
    onSecondaryContainer = Ml.AmberSoft,
    tertiary = Ml.Mint,
    onTertiary = Ml.OnMint,
    tertiaryContainer = Color(0xFF12483B),
    onTertiaryContainer = Ml.MintSoft,
    background = Ml.Ink,
    onBackground = Ml.TextPrimary,
    surface = Ml.Ink,
    onSurface = Ml.TextPrimary,
    surfaceVariant = Color(0xFF221E31),
    onSurfaceVariant = Ml.TextSecondary,
    surfaceTint = Ml.Lavender,
    inverseSurface = Ml.TextPrimary,
    inverseOnSurface = Color(0xFF1D1A29),
    error = Ml.Rose,
    onError = Ml.OnRose,
    errorContainer = Color(0xFF5A1A25),
    onErrorContainer = Ml.RoseSoft,
    outline = Ml.Outline,
    outlineVariant = Ml.OutlineVariant,
    scrim = Color(0xFF000000),
).copy(
    surfaceBright = Color(0xFF2E2942),
    surfaceDim = Ml.Ink,
    surfaceContainerLowest = Ml.SurfaceLowest,
    surfaceContainerLow = Ml.SurfaceLow,
    surfaceContainer = Ml.Surface,
    surfaceContainerHigh = Ml.SurfaceHigh,
    surfaceContainerHighest = Ml.SurfaceHighest,
)

private val AmoledScheme: ColorScheme = BaseInkScheme.copy(
    background = Ml.PureBlack,
    surface = Ml.PureBlack,
    surfaceDim = Ml.PureBlack,
    surfaceContainerLowest = Ml.PureBlack,
    surfaceContainerLow = Color(0xFF0B0A11),
    surfaceContainer = Color(0xFF111018),
    surfaceContainerHigh = Color(0xFF17151F),
    surfaceContainerHighest = Color(0xFF1F1C2B),
    surfaceVariant = Color(0xFF1A1824),
    outlineVariant = Color(0xFF262233),
)

private val AppTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.ExtraBold,
        fontSize = 46.sp, lineHeight = 50.sp, letterSpacing = (-1).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.ExtraBold,
        fontSize = 38.sp, lineHeight = 42.sp, letterSpacing = (-0.6).sp,
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 32.sp, lineHeight = 36.sp, letterSpacing = (-0.4).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 28.sp, lineHeight = 33.sp, letterSpacing = (-0.2).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 24.sp, lineHeight = 29.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 21.sp, lineHeight = 26.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp, lineHeight = 25.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp, lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp, lineHeight = 19.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 16.sp, lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 14.sp, lineHeight = 21.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp, lineHeight = 18.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp, lineHeight = 19.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 12.5.sp, lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.2.sp,
    ),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun MangaLumeTheme(
    amoled: Boolean = false,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (amoled) AmoledScheme else BaseInkScheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content,
    )
}
