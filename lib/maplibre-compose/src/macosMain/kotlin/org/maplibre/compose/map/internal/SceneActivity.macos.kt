package org.maplibre.compose.map.internal

/** A macOS app keeps the GPU while it is in the background. */
internal actual fun observeSceneActivity(
  target: () -> Any?,
  onChange: (active: Boolean) -> Unit,
): SceneActivity? = null
