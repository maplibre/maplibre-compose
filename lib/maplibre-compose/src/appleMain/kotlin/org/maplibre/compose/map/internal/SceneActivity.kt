package org.maplibre.compose.map.internal

import platform.QuartzCore.CAMetalLayer

/**
 * Reports whether [layer] can render, immediately and on each change until closed. Runs on the main
 * thread. Returns null on platforms that allow background rendering.
 */
internal expect fun observeSceneActivity(
  layer: CAMetalLayer,
  onChange: (active: Boolean) -> Unit,
): AutoCloseable?
