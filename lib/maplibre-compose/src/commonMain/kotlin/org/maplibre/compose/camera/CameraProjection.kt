package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable
import org.maplibre.compose.ExperimentalMaplibreComposeApi

/**
 * How the camera projects the 3D scene onto the screen.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface CameraProjection {
  /** Standard perspective projection. */
  public data object Perspective : CameraProjection

  /**
   * Oblique parallel height projection.
   *
   * Height does not participate in the perspective divide and instead shifts points by
   * ([heightOffsetX], [heightOffsetY]) screen pixels per pixel of height at the camera's center,
   * with x pointing right and y pointing down (so `(0.0, -1.0)` draws heights straight up). Applies
   * to the planar part of the view; spherical globe rendering always uses perspective.
   *
   * @property heightOffsetX Horizontal screen shift per unit of height, positive right. Must be
   *   finite.
   * @property heightOffsetY Vertical screen shift per unit of height, positive down. Must be
   *   finite.
   * @throws IllegalArgumentException if [heightOffsetX] or [heightOffsetY] is not finite.
   */
  @ExperimentalMaplibreComposeApi
  public data class Oblique(
    public val heightOffsetX: Double = 0.0,
    public val heightOffsetY: Double = -1.0,
  ) : CameraProjection {
    init {
      require(heightOffsetX.isFinite()) { "heightOffsetX must be finite, was $heightOffsetX" }
      require(heightOffsetY.isFinite()) { "heightOffsetY must be finite, was $heightOffsetY" }
    }
  }
}

/**
 * Keeps [CameraProjection] open: callers' `when` needs an `else` branch. The library never reports
 * it.
 */
internal data object UnspecifiedCameraProjection : CameraProjection
