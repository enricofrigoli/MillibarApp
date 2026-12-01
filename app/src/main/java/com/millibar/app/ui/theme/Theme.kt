package com.millibar.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val SlateMidnight = Color(0xFF0A101D)
val SlateSurface = Color(0xFF121B2E)
val SlateCard = Color(0xFF19253D)
val SkyAccent = Color(0xFF38BDF8)
val AmberWarm = Color(0xFFF59E0B)
val EmeraldOk = Color(0xFF22C55E)
val CoralWarn = Color(0xFFFB7185)
val IndigoSoft = Color(0xFF818CF8)

private val DarkColors = darkColorScheme(
    primary = SkyAccent,
    onPrimary = Color(0xFF062033),
    primaryContainer = Color(0xFF0F3554),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = AmberWarm,
    onSecondary = Color(0xFF2B1900),
    secondaryContainer = Color(0xFF3F2B08),
    onSecondaryContainer = Color(0xFFFDE68A),
    tertiary = IndigoSoft,
    background = SlateMidnight,
    onBackground = Color(0xFFF1F5F9),
    surface = SlateSurface,
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = SlateCard,
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF2B3A57),
    error = CoralWarn,
    onError = Color(0xFF2D0710),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0284C7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF0C4A6E),
    secondary = Color(0xFFD97706),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFEF3C7),
    onSecondaryContainer = Color(0xFF78350F),
    tertiary = Color(0xFF4F46E5),
    background = Color(0xFFF4F7FB),
    onBackground = Color(0xFF0F172A),
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE8EEF7),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    error = Color(0xFFDC2626),
    onError = Color.White,
)

private val MillibarTypography = Typography(
    displayLarge = TextStyle(
        fontSize = 60.sp,
        fontWeight = FontWeight.Light,
        letterSpacing = (-2).sp,
    ),
    headlineMedium = TextStyle(
        fontSize = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
    ),
)

@Composable
fun MillibarTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = MillibarTypography,
        content = content,
    )
}
