package org.maplibre.compose.mlnffi

import org.maplibre.compose.map.MapExtent

/**
 * A render target the host has allocated for MapLibre Native to render into. These are *borrowed*:
 * the host allocates, recycles, and frees them.
 */
internal interface MlnFfiRenderTarget {
  /** The backend MapLibre must render with to use this target. */
  val backend: MapRenderBackend

  val extent: MapExtent

  /**
   * Identifies the underlying target allocation.
   *
   * Increment this when handles change allocation, including after resize, surface loss, or pool
   * rotation. Keep the retired allocation readable until asked to draw a different one.
   */
  val generation: Long
}
