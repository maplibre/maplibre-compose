package org.maplibre.compose.interaction

import kotlin.time.Duration
import org.maplibre.compose.camera.CubicBezier
import org.maplibre.compose.interaction.internal.Momentum
import org.maplibre.compose.interaction.internal.MomentumDecay
import org.maplibre.compose.interaction.internal.MomentumDefaults
import org.maplibre.compose.interaction.internal.requireNonnegativeFinite

/**
 * How one part of the camera keeps moving after the user releases a gesture: the pan, the zoom, the
 * rotation, or the pitch. The part starts at the speed of the release and slows down by its decay,
 * which is either [friction] or [curve].
 *
 * Speeds and distances use the part's unit: dp for pan, zoom levels for zoom, and degrees for
 * rotation and pitch. Speeds are per second.
 */
@MapInteractionDsl
public class MomentumBuilder
internal constructor(from: Momentum, private val defaultFriction: MomentumDecay.Friction) {
  /** Whether a release keeps this part moving. */
  public var enabled: Boolean = from.enabled

  private var decay: MomentumDecay = from.decay

  /**
   * Slows the part by friction: its speed halves every [FrictionMomentumBuilder.halfLife] until it
   * drops to [FrictionMomentumBuilder.stopSpeed]. The block starts from this part's friction
   * settings, or from its defaults when the part eases.
   */
  public fun friction(block: FrictionMomentumBuilder.() -> Unit = {}) {
    decay =
      FrictionMomentumBuilder(decay as? MomentumDecay.Friction ?: defaultFriction)
        .apply(block)
        .build()
  }

  /**
   * Moves the part along an eased curve whose length and duration grow with the speed of each
   * release, the way a platform's own fling does. The block starts from this part's curve settings,
   * or from Android's fling with the minimum speed and maximum distance of its friction.
   */
  public fun curve(block: CurveMomentumBuilder.() -> Unit = {}) {
    val current = decay
    val from =
      current as? MomentumDecay.Curve
        ?: MomentumDefaults.AndroidFling.copy(
          minSpeed = current.minSpeed,
          maxDistance = current.maxDistance,
        )
    decay = CurveMomentumBuilder(from).apply(block).build()
  }

  internal fun build(): Momentum = Momentum(enabled, decay)
}

/**
 * Friction for one part's momentum. Speeds and distances use the part's unit; see
 * [MomentumBuilder].
 *
 * The speed halves every [halfLife]. A release faster than [maxSpeed] starts at [maxSpeed], and a
 * release that would move farther than [maxDistance] starts slower, so it ends sooner. Building the
 * options throws [IllegalArgumentException] unless [halfLife], [stopSpeed], [maxSpeed], and
 * [maxDistance] are positive and [minSpeed] is finite and not negative. [maxSpeed] and
 * [maxDistance] can be [Double.POSITIVE_INFINITY].
 */
@MapInteractionDsl
public class FrictionMomentumBuilder internal constructor(from: MomentumDecay.Friction) {
  /** How long the speed takes to halve. */
  public var halfLife: Duration = from.halfLife

  /** The speed at which the part stops. */
  public var stopSpeed: Double = from.stopSpeed

  /** The slowest release that starts momentum. */
  public var minSpeed: Double = from.minSpeed

  /** The fastest speed the part starts at. */
  public var maxSpeed: Double = from.maxSpeed

  /** The farthest the part moves. */
  public var maxDistance: Double = from.maxDistance

  internal fun build(): MomentumDecay.Friction {
    require(halfLife.isPositive() && halfLife.isFinite()) {
      "halfLife must be positive and finite, was $halfLife"
    }
    require(stopSpeed.isFinite() && stopSpeed > 0.0) {
      "stopSpeed must be positive and finite, was $stopSpeed"
    }
    requireNonnegativeFinite(minSpeed, "minSpeed")
    require(maxSpeed > 0.0) { "maxSpeed must be positive, was $maxSpeed" }
    require(maxDistance > 0.0) { "maxDistance must be positive, was $maxDistance" }
    return MomentumDecay.Friction(halfLife, stopSpeed, minSpeed, maxSpeed, maxDistance)
  }
}

/**
 * An eased glide for one part's momentum, as Android's `OverScroller` flings. Speeds and distances
 * use the part's unit; see [MomentumBuilder].
 *
 * A release at [referenceSpeed] glides for [duration], and a release at another speed for
 * [duration] times its ratio to [referenceSpeed] to the power [durationExponent]. The glide starts
 * at the release speed and follows [easing], the share of the distance covered over the share of
 * the duration. A release faster than [maxSpeed] counts as [maxSpeed], and one that would glide
 * farther than [maxDistance] counts as the speed that glides that far.
 *
 * The defaults are Android's fling in dp: a reference speed of 1000, 555.182 ms, an exponent of
 * 0.7362676, the curve (0.175, 0.5, 0.35, 1), a minimum speed of 50, and a maximum speed of 8000.
 *
 * Building the options throws [IllegalArgumentException] unless [referenceSpeed], [duration],
 * [maxSpeed], and [maxDistance] are positive, [durationExponent] is finite and above -1, [minSpeed]
 * is finite and not negative, and [easing]'s control points lie in `[0, 1]` with `x1` and `y1`
 * above 0. [maxSpeed] and [maxDistance] can be [Double.POSITIVE_INFINITY].
 */
@MapInteractionDsl
public class CurveMomentumBuilder internal constructor(from: MomentumDecay.Curve) {
  /** The release speed that glides for [duration]. */
  public var referenceSpeed: Double = from.referenceSpeed

  /** How long a release at [referenceSpeed] glides. */
  public var duration: Duration = from.duration

  /** How the duration grows with the release speed. */
  public var durationExponent: Double = from.durationExponent

  /** The share of the distance covered over the share of the duration. */
  public var easing: CubicBezier = from.easing

  /** The slowest release that starts momentum. */
  public var minSpeed: Double = from.minSpeed

  /** The fastest speed the part starts at. */
  public var maxSpeed: Double = from.maxSpeed

  /** The farthest the part moves. */
  public var maxDistance: Double = from.maxDistance

  internal fun build(): MomentumDecay.Curve {
    require(referenceSpeed.isFinite() && referenceSpeed > 0.0) {
      "referenceSpeed must be positive and finite, was $referenceSpeed"
    }
    require(duration.isPositive() && duration.isFinite()) {
      "duration must be positive and finite, was $duration"
    }
    require(durationExponent.isFinite() && durationExponent > -1.0) {
      "durationExponent must be finite and above -1, was $durationExponent"
    }
    require(
      easing.x1 > 0.0 &&
        easing.y1 > 0.0 &&
        listOf(easing.x1, easing.y1, easing.x2, easing.y2).all { it in 0.0..1.0 },
    ) {
      "easing control points must lie in [0, 1], with x1 and y1 above 0: $easing"
    }
    requireNonnegativeFinite(minSpeed, "minSpeed")
    require(maxSpeed > 0.0) { "maxSpeed must be positive, was $maxSpeed" }
    require(maxDistance > 0.0) { "maxDistance must be positive, was $maxDistance" }
    return MomentumDecay.Curve(
      referenceSpeed,
      duration,
      durationExponent,
      easing,
      minSpeed,
      maxSpeed,
      maxDistance,
    )
  }
}
