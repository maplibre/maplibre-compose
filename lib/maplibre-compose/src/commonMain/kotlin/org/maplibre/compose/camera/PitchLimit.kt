package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable
import org.maplibre.compose.map.MapOptionsDsl

/**
 * Maximum pitch ceiling for a map's camera, in degrees.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 *
 * Use [Fixed] for a constant pitch ceiling at every zoom level, or [Curve] to raise the pitch
 * ceiling smoothly as the camera zooms in.
 */
@Immutable
public sealed interface PitchLimit {
  /**
   * Constant pitch ceiling at every zoom level, in degrees.
   *
   * @property maxPitch Maximum camera pitch in degrees, in `0..180`.
   * @throws IllegalArgumentException if [maxPitch] is outside `0..180` or not finite.
   */
  @Immutable
  public data class Fixed(public val maxPitch: Double) : PitchLimit {
    init {
      require(maxPitch.isFinite() && maxPitch in 0.0..180.0) {
        "maxPitch must be finite and in 0..180, was $maxPitch"
      }
    }
  }

  /**
   * Zoom-curved pitch ceiling: holds [lowPitch] at [lowZoom] and below, [highPitch] at [highZoom]
   * and above, and interpolates between them along [easing].
   *
   * [Standard] holds `0°` at zoom `3` and below, rising along [CubicBezier.EaseInOut] to `60°` at
   * zoom `16` and above.
   *
   * @property lowZoom Apparent zoom at and below which the pitch ceiling is [lowPitch]. Must be
   *   finite and less than [highZoom].
   * @property highZoom Apparent zoom at and above which the pitch ceiling is [highPitch]. Must be
   *   finite and greater than [lowZoom].
   * @property lowPitch Pitch ceiling at [lowZoom] and below, in degrees (`0..180`). Must be at most
   *   [highPitch].
   * @property highPitch Pitch ceiling at [highZoom] and above, in degrees (`0..180`). Must be at
   *   least [lowPitch].
   * @property easing Cubic Bézier curve from `(0, 0)` to `(1, 1)` over zoom progress.
   * @throws IllegalArgumentException if any value is non-finite, [lowZoom] is not less than
   *   [highZoom], either pitch is outside `0..180`, or [lowPitch] exceeds [highPitch].
   */
  @Immutable
  public data class Curve
  private constructor(
    public val lowZoom: Double,
    public val highZoom: Double,
    public val lowPitch: Double,
    public val highPitch: Double,
    public val easing: CubicBezier,
  ) : PitchLimit {
    private constructor(
      builder: Builder,
    ) : this(
      builder.lowZoom,
      builder.highZoom,
      builder.lowPitch,
      builder.highPitch,
      builder.easing,
    )

    /** Edits [from]; omitted settings inherit. */
    public constructor(
      from: Curve = Standard,
      block: Builder.() -> Unit = {},
    ) : this(Builder(from).apply(block))

    init {
      require(lowZoom.isFinite()) { "lowZoom must be finite, was $lowZoom" }
      require(highZoom.isFinite()) { "highZoom must be finite, was $highZoom" }
      require(lowZoom < highZoom) {
        "lowZoom must be less than highZoom, was $lowZoom >= $highZoom"
      }
      require(lowPitch.isFinite() && lowPitch in 0.0..180.0) {
        "lowPitch must be finite and in 0..180, was $lowPitch"
      }
      require(highPitch.isFinite() && highPitch in 0.0..180.0) {
        "highPitch must be finite and in 0..180, was $highPitch"
      }
      require(lowPitch <= highPitch) {
        "lowPitch must be at most highPitch, was $lowPitch > $highPitch"
      }
    }

    /** Mutable builder for [PitchLimit.Curve]. */
    @MapOptionsDsl
    public class Builder internal constructor(from: Curve?) {
      /** See [Curve.lowZoom]. */
      public var lowZoom: Double = from?.lowZoom ?: 3.0

      /** See [Curve.highZoom]. */
      public var highZoom: Double = from?.highZoom ?: 16.0

      /** See [Curve.lowPitch]. */
      public var lowPitch: Double = from?.lowPitch ?: 0.0

      /** See [Curve.highPitch]. */
      public var highPitch: Double = from?.highPitch ?: 60.0

      /** See [Curve.easing]. */
      public var easing: CubicBezier = from?.easing ?: CubicBezier.EaseInOut
    }

    public companion object {
      /**
       * Default zoom-curved pitch ceiling: flat (`0°`) at zoom `3` and below, rising along
       * [CubicBezier.EaseInOut] to `60°` at zoom `16` and above.
       */
      public val Standard: Curve = Curve(Builder(from = null))
    }
  }

  public companion object {
    /** The engine default pitch ceiling ([Curve.Standard]). */
    public val Standard: PitchLimit = Curve.Standard
  }
}

/**
 * Keeps [PitchLimit] open: callers' `when` needs an `else` branch. The library never reports it.
 */
internal data object UnspecifiedPitchLimit : PitchLimit
