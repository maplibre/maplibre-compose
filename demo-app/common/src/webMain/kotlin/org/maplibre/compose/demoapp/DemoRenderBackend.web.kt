package org.maplibre.compose.demoapp

import org.maplibre.compose.map.RenderOptions

/** The browser renders with MapLibre Native over WebGL2 and has no backend choice yet. */
actual fun renderOptionsWithBackend(name: String): RenderOptions =
  throw IllegalArgumentException("The browser demo has no render backend '$name' to choose")
