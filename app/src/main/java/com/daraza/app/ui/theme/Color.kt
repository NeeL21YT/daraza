package com.daraza.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Brand palette
private val Emerald = Color(0xFF087F5B)      // Primary
private val Teal = Color(0xFF2A9D8F)         // Secondary
private val InkGreen = Color(0xFF17231D)     // Primary text (light)

// Light
private val LightBackground = Color(0xFFF7F8F5)
private val LightSurface = Color(0xFFFFFFFF)

// Dark
private val DarkBackground = Color(0xFF101714)
private val DarkSurface = Color(0xFF1B2520)

/*
 * Contrast notes (WCAG AA = 4.5:1 for body text):
 *  - white on Emerald (#087F5B)           ≈ 5.0:1
 *  - InkGreen on Teal (#2A9D8F)           ≈ 4.9:1  (white on Teal would be only ≈ 3.3:1, so onSecondary is dark)
 *  - InkGreen on LightBackground/Surface  > 14:1
 *  - secondary text (onSurfaceVariant)    > 7:1 in both themes
 *  - borders: input outline >= 4.9:1 (light) / 5.5:1 (dark); card borders (outlineVariant) >= 3.3:1 (non-text AA needs 3:1)
 *  - dark-theme text (#E4EBE6) on DarkSurface > 11:1
 */
val DarazaLightColors: ColorScheme = lightColorScheme(
    primary = Emerald,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCFEFE3),
    onPrimaryContainer = Color(0xFF05382A),
    secondary = Teal,
    onSecondary = InkGreen,
    secondaryContainer = Color(0xFFD5F0EB),
    onSecondaryContainer = Color(0xFF0F3D36),
    tertiary = Color(0xFF8A5A00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE7B8),
    onTertiaryContainer = Color(0xFF2E1D00),
    background = LightBackground,
    onBackground = InkGreen,
    surface = LightSurface,
    onSurface = InkGreen,
    surfaceVariant = Color(0xFFE6ECE7),
    onSurfaceVariant = Color(0xFF45554D),
    surfaceTint = Emerald,
    outline = Color(0xFF5F7167),         // input borders: 4.9:1 on background
    outlineVariant = Color(0xFF7C8D84),  // card borders/dividers: >= 3.3:1 on background and cards
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    surfaceBright = LightSurface,
    surfaceDim = Color(0xFFE9ECE6),
    surfaceContainerLowest = LightSurface,
    surfaceContainerLow = Color(0xFFF3F5F0),
    surfaceContainer = Color(0xFFEEF1EB),
    surfaceContainerHigh = Color(0xFFE8ECE5),
    surfaceContainerHighest = Color(0xFFE2E7E0),
)

val DarazaDarkColors: ColorScheme = darkColorScheme(
    primary = Color(0xFF5ED3AA),
    onPrimary = Color(0xFF003826),
    primaryContainer = Color(0xFF0B5A42),
    onPrimaryContainer = Color(0xFFBDF2DD),
    secondary = Color(0xFF4DBFAF),
    onSecondary = Color(0xFF00201B),
    secondaryContainer = Color(0xFF1E4A43),
    onSecondaryContainer = Color(0xFFCFEFE8),
    tertiary = Color(0xFFF2C46B),
    onTertiary = Color(0xFF3E2A00),
    tertiaryContainer = Color(0xFF5B3F00),
    onTertiaryContainer = Color(0xFFFFE7B8),
    background = DarkBackground,
    onBackground = Color(0xFFE4EBE6),
    surface = DarkSurface,
    onSurface = Color(0xFFE4EBE6),
    surfaceVariant = Color(0xFF26332D),
    onSurfaceVariant = Color(0xFFB7C4BC),
    surfaceTint = Color(0xFF5ED3AA),
    outline = Color(0xFF81918A),
    outlineVariant = Color(0xFF6E7F77),  // card borders/dividers: >= 3.7:1 on background and cards
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
    surfaceBright = Color(0xFF2B3731),
    surfaceDim = DarkBackground,
    surfaceContainerLowest = Color(0xFF0B110E),
    surfaceContainerLow = Color(0xFF16201B),
    surfaceContainer = DarkSurface,
    surfaceContainerHigh = Color(0xFF222E28),
    surfaceContainerHighest = Color(0xFF2B3731),
)
