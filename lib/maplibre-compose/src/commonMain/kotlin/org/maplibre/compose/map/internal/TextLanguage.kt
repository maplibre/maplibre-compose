package org.maplibre.compose.map.internal

import androidx.compose.ui.text.intl.Locale

/**
 * Converts [this] Compose [Locale] to the BCP 47 tag that MapLibre Native's `textLanguage` option
 * accepts, or an empty string when null, undetermined (`und`), or not a valid BCP 47 tag.
 */
internal fun Locale?.toEngineTextLanguage(): String {
  val tag = this?.toLanguageTag()?.trim().orEmpty()
  if (tag.isEmpty() || tag.equals("und", ignoreCase = true)) return ""
  return if (isBcp47LanguageTag(tag)) tag else ""
}

/**
 * Matches MapLibre Native's BCP 47 tag validation: subtags of 1 to 8 ASCII letters or digits,
 * joined by hyphens.
 */
internal fun isBcp47LanguageTag(tag: String): Boolean =
  tag.isNotEmpty() &&
    tag.split('-').all { subtag ->
      subtag.length in 1..8 &&
        subtag.all { ch -> ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' }
    }
