package com.millibar.app.domain.i18n

import androidx.compose.runtime.compositionLocalOf
import kotlinx.serialization.Serializable
import java.util.Locale

@Serializable
enum class AppLanguagePref(val code: String) {
    SYSTEM("system"),
    EN("en"),
    DE("de"),
    IT("it");

    val displayName: String
        get() = when (this) {
            SYSTEM -> tr("System", "System", "Sistema")
            EN -> "English"
            DE -> "Deutsch"
            IT -> "Italiano"
        }

    companion object {
        fun fromCode(raw: String?): AppLanguagePref =
            entries.firstOrNull { it.code.equals(raw?.trim(), ignoreCase = true) } ?: SYSTEM
    }
}

enum class LangCode(val isoCode: String, val javaLocale: Locale) {
    EN("en", Locale.ENGLISH),
    DE("de", Locale.GERMAN),
    IT("it", Locale.ITALIAN),
}

/**
 * Lightweight, zero-overhead trilingual localization engine (English, German, Italian)
 * shared across pure-Kotlin domain engines and Jetpack Compose UI.
 */
object I18n {
    @Volatile
    var activeLang: LangCode = LangCode.EN

    fun resolveLangCode(pref: AppLanguagePref, systemLocale: Locale = Locale.getDefault()): LangCode =
        when (pref) {
            AppLanguagePref.EN -> LangCode.EN
            AppLanguagePref.DE -> LangCode.DE
            AppLanguagePref.IT -> LangCode.IT
            AppLanguagePref.SYSTEM -> when (systemLocale.language.lowercase(Locale.ROOT)) {
                "de" -> LangCode.DE
                "it" -> LangCode.IT
                else -> LangCode.EN
            }
        }

    fun applyPreference(pref: AppLanguagePref, systemLocale: Locale = Locale.getDefault()): LangCode {
        val resolved = resolveLangCode(pref, systemLocale)
        activeLang = resolved
        return resolved
    }
}

/** Selects the active English, German, or Italian string with O(1) volatile read. */
fun tr(en: String, de: String, it: String): String = when (I18n.activeLang) {
    LangCode.DE -> de
    LangCode.IT -> it
    LangCode.EN -> en
}

/** The singular for exactly one, the plural otherwise: the rule English, German and Italian share ("1 city", "0 cities"). */
fun plural(n: Int, one: String, other: String): String = if (n == 1) one else other

val LocalLangCode = compositionLocalOf { LangCode.EN }
