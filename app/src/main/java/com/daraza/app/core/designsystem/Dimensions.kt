package com.daraza.app.core.designsystem

import androidx.compose.ui.unit.dp

/** Spacing scale (4dp grid). Use these instead of ad-hoc dp literals. */
object Spacing {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 24.dp
    val xl = 32.dp
    val xxl = 48.dp

    /** Horizontal gutter shared by every screen. */
    val screenHorizontal = md
}

/** Corner radii. Mapped onto Material shapes in `ui.theme.Shape`. */
object Radius {
    val small = 10.dp
    val medium = 14.dp
    val large = 18.dp
    val extraLarge = 24.dp
}

/** Sizes for touch targets and icons. */
object Size {
    /** Minimum interactive size (Material/WCAG touch-target guidance). */
    val minTouchTarget = 48.dp
    val iconSmall = 20.dp
    val icon = 24.dp
    val iconLarge = 40.dp
    val fab = 56.dp
}
