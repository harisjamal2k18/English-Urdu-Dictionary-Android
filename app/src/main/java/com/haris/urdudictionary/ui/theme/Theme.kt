package com.haris.urdudictionary.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.haris.urdudictionary.data.prefs.AppThemeOption

private val LightColors = lightColorScheme(
    primary = Color(0xFF0E6BA8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6ECFF),
    onPrimaryContainer = Color(0xFF002642),
    secondary = Color(0xFF2B7A78),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3F2EF),
    onSecondaryContainer = Color(0xFF092E2D),
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF0F172A),
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFEAF0F6),
    onSurfaceVariant = Color(0xFF475569),
    outlineVariant = Color(0xFFD5DFEA)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF7CC4FA),
    onPrimary = Color(0xFF003258),
    primaryContainer = Color(0xFF004A7C),
    onPrimaryContainer = Color(0xFFD1E9FF),
    secondary = Color(0xFF74D3CE),
    onSecondary = Color(0xFF003735),
    secondaryContainer = Color(0xFF144E4B),
    onSecondaryContainer = Color(0xFFBDF2EF),
    background = Color(0xFF0E141B),
    onBackground = Color(0xFFE6EDF5),
    surface = Color(0xFF161F29),
    onSurface = Color(0xFFE6EDF5),
    surfaceVariant = Color(0xFF23303E),
    onSurfaceVariant = Color(0xFFAAB8C7),
    outlineVariant = Color(0xFF2E3D4D)
)

private val SepiaColors = lightColorScheme(
    primary = Color(0xFF7C4D25),
    onPrimary = Color(0xFFFFFBF5),
    primaryContainer = Color(0xFFF3DEC4),
    onPrimaryContainer = Color(0xFF3A200B),
    secondary = Color(0xFF5D6B3C),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE4ECD1),
    onSecondaryContainer = Color(0xFF232B12),
    background = Color(0xFFF7EFE2),
    onBackground = Color(0xFF2C2218),
    surface = Color(0xFFFDF8F0),
    onSurface = Color(0xFF2C2218),
    surfaceVariant = Color(0xFFEDE0CC),
    onSurfaceVariant = Color(0xFF635241),
    outlineVariant = Color(0xFFDCCAB2)
)

private val EmeraldColors = lightColorScheme(
    primary = Color(0xFF0F6B4E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCFF2E3),
    onPrimaryContainer = Color(0xFF052E20),
    secondary = Color(0xFF9E7022),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF9E8C7),
    onSecondaryContainer = Color(0xFF3B2806),
    background = Color(0xFFF3F8F5),
    onBackground = Color(0xFF10241D),
    surface = Color(0xFFFCFFFD),
    onSurface = Color(0xFF10241D),
    surfaceVariant = Color(0xFFE0ECE5),
    onSurfaceVariant = Color(0xFF425D52),
    outlineVariant = Color(0xFFC8DCD1)
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 24.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    )
)

@Composable
fun UrduDictionaryTheme(
    themeOption: AppThemeOption,
    content: @Composable () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val colors: ColorScheme = when (themeOption) {
        AppThemeOption.SYSTEM -> if (isDark) DarkColors else LightColors
        AppThemeOption.LIGHT -> LightColors
        AppThemeOption.DARK -> DarkColors
        AppThemeOption.SEPIA -> SepiaColors
        AppThemeOption.EMERALD -> EmeraldColors
    }

    MaterialTheme(
        colorScheme = colors,
        typography = AppTypography,
        content = content
    )
}
