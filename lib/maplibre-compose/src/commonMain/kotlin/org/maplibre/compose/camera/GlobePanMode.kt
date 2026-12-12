package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable

/**
 * How pan, fling, and anchored zoom gestures move the camera on a globe.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface GlobePanMode {
  /** Holds the camera's bearing fixed while panning and zooming, stopping at the poles. */
  public data object Turntable : GlobePanMode

  /**
   * Turns the planet freely in 3D like a trackball: drags and anchored zooms turn the bearing with
   * the planet and can cross the poles whenever [CameraConstraints.bearingLimit] allows free
   * bearing at the current zoom. Falls back to [Turntable] while bearing is locked.
   */
  public data object Trackball : GlobePanMode
}

/**
 * Keeps [GlobePanMode] open: callers' `when` needs an `else` branch. The library never reports it.
 */
internal data object UnspecifiedGlobePanMode : GlobePanMode
