package org.maplibre.compose.demoapp

import org.maplibre.compose.map.RenderBackend
import org.maplibre.compose.map.RenderOptions

/** Accepts `metal`, `vulkan`, or `opengl`, in any case. */
actual fun renderOptionsWithBackend(name: String): RenderOptions {
  val backend =
    requireNotNull(RenderBackend.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }) {
      "Unknown render backend '$name'; expected one of " +
        RenderBackend.entries.joinToString { it.name.lowercase() }
    }
  return RenderOptions { renderBackend = backend }
}
