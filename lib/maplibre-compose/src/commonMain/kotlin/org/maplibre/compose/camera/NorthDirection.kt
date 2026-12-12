package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable

/** A geographic pole. Closed. */
public enum class Pole {
  /** The North Pole (`90° N`). */
  North,

  /** The South Pole (`90° S`). */
  South,
}

/**
 * Where true geographic North points on screen, ignoring pitch perspective.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface NorthDirection {
  /**
   * True geographic North points along [angleDegrees], measured clockwise from screen-up in `(-180,
   * 180]`.
   */
  @Immutable public data class Angle(public val angleDegrees: Double) : NorthDirection

  /**
   * The location lies at a geographic [pole], where meridians converge and North has no unique
   * screen direction.
   */
  @Immutable public data class AtPole(public val pole: Pole) : NorthDirection

  /**
   * The active projection has no geographic North (for example, a planar projection), or the
   * location is outside the projection's domain or occluded on the far side of the globe.
   */
  public data object Unavailable : NorthDirection
}

/**
 * Keeps [NorthDirection] open: callers' `when` needs an `else` branch. The library never reports
 * it.
 */
internal data object UnspecifiedNorthDirection : NorthDirection
