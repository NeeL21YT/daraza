package com.daraza.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import com.daraza.app.core.designsystem.Radius

val DarazaShapes = Shapes(
    extraSmall = RoundedCornerShape(4),
    small = RoundedCornerShape(Radius.small),
    medium = RoundedCornerShape(Radius.medium),
    large = RoundedCornerShape(Radius.large),
    extraLarge = RoundedCornerShape(Radius.extraLarge),
)
