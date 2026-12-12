package org.maplibre.compose.map.internal

import platform.QuartzCore.CAMetalLayer

internal actual fun observeSceneActivity(
  layer: CAMetalLayer,
  onChange: (active: Boolean) -> Unit,
): AutoCloseable? = null
