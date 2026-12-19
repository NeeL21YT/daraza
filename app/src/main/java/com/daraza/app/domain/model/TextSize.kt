package com.daraza.app.domain.model

/**
 * User-selectable text size, applied on top of the device's own font-size setting.
 * [multiplier] is a UI scale factor (not a financial value). [storageValue] is persisted.
 */
enum class TextSize(val storageValue: String, val multiplier: Float) {
    STANDARD("standard", 1.0f),
    LARGE("large", 1.15f),
    EXTRA_LARGE("extra_large", 1.3f),
    ;

    /** Combines the system font scale with this choice, never exceeding [MAX_FONT_SCALE] (or the system value if already higher). */
    fun effectiveFontScale(systemFontScale: Float): Float =
        (systemFontScale * multiplier).coerceAtMost(maxOf(systemFontScale, MAX_FONT_SCALE))

    companion object {
        const val MAX_FONT_SCALE = 2.0f
        val Default = STANDARD

        fun fromStorageValue(value: String?): TextSize =
            entries.firstOrNull { it.storageValue == value } ?: Default
    }
}
