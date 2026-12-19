package com.daraza.app.domain.model

/** User-selectable appearance. [storageValue] is the stable string persisted in DataStore. */
enum class ThemeMode(val storageValue: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    ;

    companion object {
        val Default = SYSTEM

        /** Unknown or missing values fall back to [Default] so a bad write can never break startup. */
        fun fromStorageValue(value: String?): ThemeMode =
            entries.firstOrNull { it.storageValue == value } ?: Default
    }
}
