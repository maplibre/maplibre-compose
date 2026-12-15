package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable

/**
 * The point that a gesture holds fixed on the screen while zooming, rotating, or pitching.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface GestureAnchor {
  /** The gesture's focal point: pointer position, pinch midpoint, or tap position. */
  public data object FocalPoint : GestureAnchor

  /** The camera's center, where its focus places it in the visible area. */
  public data object CameraCenter : GestureAnchor
}

/**
 * Keeps [GestureAnchor] open: callers' `when` needs an `else` branch. The library never reports it.
 */
internal data object UnspecifiedGestureAnchor : GestureAnchor
