package com.daraza.app.domain.model

import java.util.Locale

/** Supported languages for the Daraza app interface. English is the default. */
enum class AppLanguage(val storageValue: String, val languageTag: String) {
    ENGLISH("english", "en"),
    HINDI("hindi", "hi"),
    ;

    fun toLocale(): Locale = Locale.forLanguageTag(languageTag)

    companion object {
        val Default = ENGLISH

        fun fromStorageValue(value: String?): AppLanguage =
            entries.firstOrNull { it.storageValue == value } ?: Default
    }
}

