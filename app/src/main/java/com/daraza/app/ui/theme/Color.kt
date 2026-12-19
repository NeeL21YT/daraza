package com.daraza.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Brand palette aligned with the Daraza green fintech mockups
private val Emerald = Color(0xFF0B633A)      // Deep rich emerald (primary CTA & active pills)
private val Teal = Color(0xFF21877B)         // Secondary teal accent
private val InkGreen = Color(0xFF14211A)     // Crisp high-contrast body ink (light)

// Light surfaces (warm cream paper + pure white elevated cards)
private val LightBackground = Color(0xFFF8F7F2)
private val LightSurface = Color(0xFFFFFFFF)

// Dark surfaces (deep calm forest emerald, never muddy)
private val DarkBackground = Color(0xFF0E1512)
private val DarkSurface = Color(0xFF17221D)

/*
 * Contrast notes (WCAG AA = 4.5:1 for body text):
 *  - white on Emerald (#0B633A)           > 7.0:1
 *  - InkGreen on LightBackground/Surface  > 14:1
 *  - secondary text (onSurfaceVariant)    > 6.5:1 in both themes
 *  - input borders (outline)              >= 4.9:1
 *  - dark-theme text (#E7EFEA) on DarkSurface > 11:1
 */
val DarazaLightColors: ColorScheme = lightColorScheme(
    primary = Emerald,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD9F0E1),
    onPrimaryContainer = Color(0xFF063D23),
    secondary = Teal,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDF0EE),
    onSecondaryContainer = Color(0xFF0D423D),
    tertiary = Color(0xFF8C5A08),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFAF0D8),
    onTertiaryContainer = Color(0xFF3E2600),
    background = LightBackground,
    onBackground = InkGreen,
    surface = LightSurface,
    onSurface = InkGreen,
    surfaceVariant = Color(0xFFECEFE9),
    onSurfaceVariant = Color(0xFF4B5C53),
    surfaceTint = Emerald,
    outline = Color(0xFF5D6E64),
    outlineVariant = Color(0xFFCBD4CE),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFFCE6E6),
    onErrorContainer = Color(0xFF6B1511),
    surfaceBright = LightSurface,
    surfaceDim = Color(0xFFECEAE1),
    surfaceContainerLowest = LightSurface,
    surfaceContainerLow = Color(0xFFF4F3ED),
    surfaceContainer = Color(0xFFEFEEE7),
    surfaceContainerHigh = Color(0xFFE8E8E0),
    surfaceContainerHighest = Color(0xFFE1E2DA),
)

val DarazaDarkColors: ColorScheme = darkColorScheme(
    primary = Color(0xFF5ED3AA),
    onPrimary = Color(0xFF003826),
    primaryContainer = Color(0xFF0E4D31),
    onPrimaryContainer = Color(0xFFCFF6E4),
    secondary = Color(0xFF4DBFAF),
    onSecondary = Color(0xFF00201B),
    secondaryContainer = Color(0xFF1A4640),
    onSecondaryContainer = Color(0xFFCFF0EA),
    tertiary = Color(0xFFF2C46B),
    onTertiary = Color(0xFF3E2A00),
    tertiaryContainer = Color(0xFF523904),
    onTertiaryContainer = Color(0xFFFFE7B8),
    background = DarkBackground,
    onBackground = Color(0xFFE7EFEA),
    surface = DarkSurface,
    onSurface = Color(0xFFE7EFEA),
    surfaceVariant = Color(0xFF223029),
    onSurfaceVariant = Color(0xFFB6C6BD),
    surfaceTint = Color(0xFF5ED3AA),
    outline = Color(0xFF7D8E85),
    outlineVariant = Color(0xFF35453C),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF6E1A16),
    onErrorContainer = Color(0xFFFCE6E6),
    surfaceBright = Color(0xFF26352E),
    surfaceDim = DarkBackground,
    surfaceContainerLowest = Color(0xFF0A100D),
    surfaceContainerLow = Color(0xFF131D18),
    surfaceContainer = DarkSurface,
    surfaceContainerHigh = Color(0xFF1F2C26),
    surfaceContainerHighest = Color(0xFF293730),
)

/**
 * Extended pastel and gradient tokens from the Daraza visual system that have no direct
 * Material 3 slot. Exposed via `DarazaTheme.colors`.
 */
@Immutable
data class DarazaExtendedColors(
    val heroStart: Color,
    val heroEnd: Color,
    val heroGlow: Color,
    val onHero: Color,
    val onHeroMuted: Color,
    val mintTile: Color,
    val onMintTile: Color,
    val tealTile: Color,
    val onTealTile: Color,
    val amberTile: Color,
    val onAmberTile: Color,
    val roseTile: Color,
    val onRoseTile: Color,
    val neutralTile: Color,
    val onNeutralTile: Color,
    val incomeText: Color,
    val expenseText: Color,
    val hairlineBorder: Color,
    val segmentedTrack: Color,
    val bubbleUser: Color,
    val onBubbleUser: Color,
    val iconCircleBg: Color,
    val chartLightBar: Color,
    val chartDarkBar: Color,
)

val LightExtendedColors = DarazaExtendedColors(
    heroStart = Color(0xFF0A5C35),
    heroEnd = Color(0xFF167E4D),
    heroGlow = Color(0xFFF2BD4F),
    onHero = Color(0xFFFFFFFF),
    onHeroMuted = Color(0xFFD7EFE2),
    mintTile = Color(0xFFE7F3EA),
    onMintTile = Color(0xFF0B5533),
    tealTile = Color(0xFFE3F1F0),
    onTealTile = Color(0xFF0E4F4C),
    amberTile = Color(0xFFFAF0DB),
    onAmberTile = Color(0xFF945D06),
    roseTile = Color(0xFFFBE7E7),
    onRoseTile = Color(0xFFB3261E),
    neutralTile = Color(0xFFECEEE9),
    onNeutralTile = Color(0xFF45554D),
    incomeText = Color(0xFF117A47),
    expenseText = Color(0xFFC43434),
    hairlineBorder = Color(0xFFE2E4DD),
    segmentedTrack = Color(0xFFF0F1EB),
    bubbleUser = Color(0xFFDCF2DF),
    onBubbleUser = Color(0xFF112218),
    iconCircleBg = Color(0xFFEBF5EE),
    chartLightBar = Color(0xFFA9DCC0),
    chartDarkBar = Color(0xFF0B633A),
)

val DarkExtendedColors = DarazaExtendedColors(
    heroStart = Color(0xFF0D462B),
    heroEnd = Color(0xFF16613E),
    heroGlow = Color(0xFFE5B44C),
    onHero = Color(0xFFF1F7F3),
    onHeroMuted = Color(0xFFC5E3D3),
    mintTile = Color(0xFF183125),
    onMintTile = Color(0xFF7BE2B5),
    tealTile = Color(0xFF162C2D),
    onTealTile = Color(0xFF6DD4CE),
    amberTile = Color(0xFF2D2514),
    onAmberTile = Color(0xFFF3C669),
    roseTile = Color(0xFF351B1B),
    onRoseTile = Color(0xFFF29B98),
    neutralTile = Color(0xFF222E28),
    onNeutralTile = Color(0xFFB6C6BD),
    incomeText = Color(0xFF67DFAA),
    expenseText = Color(0xFFF29B98),
    hairlineBorder = Color(0xFF2C3B33),
    segmentedTrack = Color(0xFF17211C),
    bubbleUser = Color(0xFF174A33),
    onBubbleUser = Color(0xFFEAF6EE),
    iconCircleBg = Color(0xFF1C3529),
    chartLightBar = Color(0xFF2C6B4E),
    chartDarkBar = Color(0xFF5ED3AA),
)

val LocalDarazaColors = staticCompositionLocalOf { LightExtendedColors }
