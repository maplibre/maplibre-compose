package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable

/**
 * How pan, fling, and anchored zoom gestures move the camera on a globe.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface GlobePanMode {
  /**
   * Preserves the camera's geographic bearing while panning and clamps latitude to the poles (with
   * optional polar rubber-banding when pan elasticity is enabled).
   */
  public data object Turntable : GlobePanMode

  /**
   * Rolls the globe freely as a 3D sphere, including across the poles, without preserving a fixed
   * north-up orientation.
   */
  public data object Trackball : GlobePanMode
}

/**
 * Keeps [GlobePanMode] open: callers' `when` needs an `else` branch. The library never reports it.
 */
internal data object UnspecifiedGlobePanMode : GlobePanMode
