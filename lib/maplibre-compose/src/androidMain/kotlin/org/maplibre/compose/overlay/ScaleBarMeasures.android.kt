package org.maplibre.compose.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import dev.sargunv.regionalpreferences.MeasurementSystem
import dev.sargunv.regionalpreferences.SystemRegionalPreferences
import dev.sargunv.regionalpreferences.read

/**
 * Reads the first locale of [LocalConfiguration], which apps override to show their own language,
 * so the scale bar follows that override while it stays on screen.
 */
@Composable
internal actual fun systemMeasurementSystem(): MeasurementSystem? {
  val locales = LocalConfiguration.current.locales
  val locale = if (locales.isEmpty) null else locales[0]
  return remember(locale) {
    locale?.let { SystemRegionalPreferences.read(it).measurementSystem }
  }
}
