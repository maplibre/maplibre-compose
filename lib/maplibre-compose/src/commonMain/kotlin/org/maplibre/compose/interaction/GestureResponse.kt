package org.maplibre.compose.interaction

/**
 * The point that a gesture's zoom holds in place.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
internal enum class GestureAnchor {
  /** The point under the pointer. */
  Input,

  /** The camera's center, which the padding offsets. */
  CameraCenter,
}

/**
 * Which vertical drag direction zooms in during quick zoom: tap, then press again and drag up or
 * down.
 *
 * Closed. A vertical drag goes either up or down.
 */
internal enum class QuickZoomDirection {
  /** Dragging down zooms in and dragging up zooms out, as in Google Maps. */
  DownZoomsIn,

  /** Dragging up zooms in and dragging down zooms out, as in Apple Maps. */
  UpZoomsIn,
}
