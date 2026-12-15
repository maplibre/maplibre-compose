package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/**
 * Where the camera's center appears in the map's visible area, as a fraction of that area's size.
 *
 * The visible area is the map less its viewport insets; see
 * [MaplibreMap][org.maplibre.compose.map.MaplibreMap]. [x] runs from the area's left edge (0) to
 * its right edge (1), and [y] from its top edge (0) to its bottom edge (1). [Center] puts the
 * camera's center in the middle of the area, and `CameraFocus(0.5, 0.75)` puts it three quarters of
 * the way down, as a navigation app does with the user's location.
 *
 * Camera animations animate the focus like the bearing.
 *
 * @property x Horizontal position, from 0 at the left edge to 1 at the right edge.
 * @property y Vertical position, from 0 at the top edge to 1 at the bottom edge.
 * @throws IllegalArgumentException unless [x] and [y] are in `0..1`.
 */
@Immutable
@Serializable
public data class CameraFocus(public val x: Double, public val y: Double) {
  init {
    require(x in 0.0..1.0) { "x must be in 0..1, was $x" }
    require(y in 0.0..1.0) { "y must be in 0..1, was $y" }
  }

  public companion object {
    /** The middle of the visible area. */
    public val Center: CameraFocus = CameraFocus(0.5, 0.5)
  }
}
