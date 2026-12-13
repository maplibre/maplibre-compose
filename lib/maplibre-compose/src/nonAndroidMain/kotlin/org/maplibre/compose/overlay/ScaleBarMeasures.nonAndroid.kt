package org.maplibre.compose.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalLocale
import dev.sargunv.regionalpreferences.MeasurementSystem
import dev.sargunv.regionalpreferences.SystemRegionalPreferences

/**
 * Reads the OS setting, which doesn't depend on the app's language, again when the locale changes.
 */
@Composable
internal actual fun systemMeasurementSystem(): MeasurementSystem? =
  remember(LocalLocale.current) { SystemRegionalPreferences.measurementSystem() }
