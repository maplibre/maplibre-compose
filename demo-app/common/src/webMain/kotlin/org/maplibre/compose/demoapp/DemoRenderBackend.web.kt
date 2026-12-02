package org.maplibre.compose.demoapp

import org.maplibre.compose.map.RenderOptions

/** The browser renders with MapLibre GL JS, which has no backend to choose. */
actual fun renderOptionsWithBackend(name: String): RenderOptions =
  throw IllegalArgumentException("The browser demo has no render backend '$name' to choose")
