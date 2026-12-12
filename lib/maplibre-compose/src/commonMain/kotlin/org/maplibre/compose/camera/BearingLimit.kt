package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable

/**
 * Bearing constraint for a map's camera, in degrees clockwise from north.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface BearingLimit {
  /** Bearing is unconstrained at every zoom level. */
  public data object Free : BearingLimit

  /**
   * Bearing is locked to [bearing] degrees clockwise from north at every zoom level.
   *
   * @property bearing Locked camera bearing in degrees clockwise from north. Must be finite.
   * @throws IllegalArgumentException if [bearing] is not finite.
   */
  @Immutable
  public data class Locked(public val bearing: Double = 0.0) : BearingLimit {
    init {
      require(bearing.isFinite()) { "bearing must be finite, was $bearing" }
    }
  }

  /**
   * Bearing is free at high zoom and locks to [bearing] degrees clockwise from north when apparent
   * zoom is below [minZoom].
   *
   * @property minZoom Apparent zoom below which bearing locks to [bearing]. Must be finite.
   * @property bearing Locked camera bearing in degrees clockwise from north. Must be finite.
   * @throws IllegalArgumentException if [minZoom] or [bearing] is not finite.
   */
  @Immutable
  public data class LockedBelow(
    public val minZoom: Double = 5.5,
    public val bearing: Double = 0.0,
  ) : BearingLimit {
    init {
      require(minZoom.isFinite()) { "minZoom must be finite, was $minZoom" }
      require(bearing.isFinite()) { "bearing must be finite, was $bearing" }
    }
  }

  public companion object {
    /** Always locked north-up (`0°`). */
    public val NorthUp: BearingLimit = Locked(bearing = 0.0)

    /** The engine default: free at high zoom, north-up below zoom `5.5`. */
    public val Standard: BearingLimit = LockedBelow(minZoom = 5.5, bearing = 0.0)
  }
}

/**
 * Keeps [BearingLimit] open: callers' `when` needs an `else` branch. The library never reports it.
 */
internal data object UnspecifiedBearingLimit : BearingLimit
