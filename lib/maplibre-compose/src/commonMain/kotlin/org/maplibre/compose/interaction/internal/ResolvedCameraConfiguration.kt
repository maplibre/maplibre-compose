package org.maplibre.compose.interaction.internal

internal enum class CameraComponent {
  Pan,
  Zoom,
  Rotate,
  Pitch,
}

internal data class GestureCallbacks(
  /** Runs as a gesture starts moving each part. */
  val onStart: Map<CameraComponent, () -> Unit> = emptyMap(),
  val onGestureStart: (() -> Unit)? = null,
)
