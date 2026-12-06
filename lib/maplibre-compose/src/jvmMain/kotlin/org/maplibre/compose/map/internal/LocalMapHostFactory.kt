package org.maplibre.compose.map.internal

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf

/** Test-only replacement for the platform host factory, injected at the desktop boundary. */
internal val LocalMapHostFactory: ProvidableCompositionLocal<MapHostFactory?> =
  staticCompositionLocalOf {
    null
  }
