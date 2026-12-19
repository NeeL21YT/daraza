package com.daraza.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.daraza.app.domain.model.TextSize
import com.daraza.app.domain.model.ThemeMode

/**
 * The single place where a [ThemeMode] preference becomes light or dark.
 * Every consumer (Compose theme, system-bar styling) goes through this.
 */
fun ThemeMode.resolveIsDark(systemIsDark: Boolean): Boolean = when (this) {
    ThemeMode.SYSTEM -> systemIsDark
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

object DarazaTheme {
    val colors: DarazaExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalDarazaColors.current
}

/**
 * Daraza's Material 3 theme. Dynamic (wallpaper) colour is intentionally not used so the
 * brand looks the same on every device. [textSize] scales all text (sp) on top of the
 * device's own font-size setting; layout (dp) is unaffected.
 */
@Composable
fun DarazaTheme(
    darkTheme: Boolean,
    textSize: TextSize = TextSize.Default,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val scaledDensity = Density(
        density = density.density,
        fontScale = textSize.effectiveFontScale(density.fontScale),
    )
    val extendedColors = if (darkTheme) DarkExtendedColors else LightExtendedColors
    CompositionLocalProvider(
        LocalDensity provides scaledDensity,
        LocalDarazaColors provides extendedColors,
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarazaDarkColors else DarazaLightColors,
            typography = DarazaTypography,
            shapes = DarazaShapes,
            content = content,
        )
    }
}
