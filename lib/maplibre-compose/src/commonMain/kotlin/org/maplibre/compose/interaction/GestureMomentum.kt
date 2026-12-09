package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import kotlin.time.Duration
import org.maplibre.compose.camera.CubicBezier
import org.maplibre.compose.interaction.internal.MomentumDefaults
import org.maplibre.compose.interaction.internal.requireNonnegativeFinite

/**
 * How one camera axis keeps moving after the user releases a gesture.
 *
 * Speeds and distances use the axis's unit: dp for pan, zoom levels for zoom, and degrees for
 * rotation and pitch. Speeds are per second.
 *
 * @property enabled Whether a release keeps this axis moving.
 * @property decay How the glide slows down after release.
 */
@Immutable
public data class GestureMomentum
internal constructor(public val enabled: Boolean, public val decay: MomentumDecay) {
  /**
   * Mutable builder for [GestureMomentum].
   *
   * The axis starts at the speed of the release and slows down by its [decay], which is either
   * [friction] or [curve].
   */
  @MapInteractionDsl
  public class Builder
  internal constructor(from: GestureMomentum, private val defaultFriction: MomentumDecay.Friction) {
    /** Whether a release keeps this axis moving. */
    public var enabled: Boolean = from.enabled

    private var decay: MomentumDecay = from.decay

    /**
     * Slows the axis by friction: its speed halves every [FrictionMomentumBuilder.halfLife] until
     * it drops to [FrictionMomentumBuilder.stopSpeed]. The block starts from this axis's friction
     * settings, or from its defaults when the axis eases.
     */
    public fun friction(block: FrictionMomentumBuilder.() -> Unit = {}) {
      decay =
        FrictionMomentumBuilder(decay as? MomentumDecay.Friction ?: defaultFriction)
          .apply(block)
          .build()
    }

    /**
     * Moves the axis along an eased curve whose length and duration grow with the speed of each
     * release, the way a platform's own fling does. The block starts from this axis's curve
     * settings, or from Android's fling with the minimum speed and maximum distance of its
     * friction.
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

    internal fun build(): GestureMomentum = GestureMomentum(enabled, decay)
  }
}

/**
 * How one axis's momentum slows down after a release.
 *
 * Speeds and distances use the axis's unit: dp for pan, zoom levels for zoom, and degrees for
 * rotation and pitch, with speeds per second. [Double.POSITIVE_INFINITY] means no limit.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface MomentumDecay {
  /** The slowest release that starts momentum. */
  public val minSpeed: Double

  /** The fastest speed the axis starts at. */
  public val maxSpeed: Double

  /** The farthest the axis moves. */
  public val maxDistance: Double

  /**
   * Exponential friction decay: speed halves every [halfLife] until it drops to [stopSpeed].
   *
   * @property halfLife How long the speed takes to halve.
   * @property stopSpeed The speed at which the axis stops.
   * @property minSpeed The slowest release that starts momentum.
   * @property maxSpeed The fastest speed the axis starts at.
   * @property maxDistance The farthest the axis moves.
   */
  @Immutable
  public data class Friction
  internal constructor(
    public val halfLife: Duration,
    public val stopSpeed: Double,
    override val minSpeed: Double,
    override val maxSpeed: Double,
    override val maxDistance: Double,
  ) : MomentumDecay

  /**
   * An eased glide whose duration scales with release speed, matching Android's `OverScroller`.
   *
   * @property referenceSpeed The release speed that glides for [duration].
   * @property duration How long a release at [referenceSpeed] glides.
   * @property durationExponent How the duration grows with the release speed.
   * @property easing The share of the distance covered over the share of the duration.
   * @property minSpeed The slowest release that starts momentum.
   * @property maxSpeed The fastest speed the axis starts at.
   * @property maxDistance The farthest the axis moves.
   */
  @Immutable
  public data class Curve
  internal constructor(
    public val referenceSpeed: Double,
    public val duration: Duration,
    public val durationExponent: Double,
    public val easing: CubicBezier,
    override val minSpeed: Double,
    override val maxSpeed: Double,
    override val maxDistance: Double,
  ) : MomentumDecay
}

/**
 * Keeps [MomentumDecay] open: callers' `when` needs an `else` branch. The library never reports it.
 */
internal data object UnspecifiedMomentumDecay : MomentumDecay {
  override val minSpeed: Double = 0.0
  override val maxSpeed: Double = 0.0
  override val maxDistance: Double = 0.0
}

/**
 * Friction for one axis's momentum. Speeds and distances use the axis's unit; see
 * [GestureMomentum].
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

  /** The speed at which the axis stops. */
  public var stopSpeed: Double = from.stopSpeed

  /** The slowest release that starts momentum. */
  public var minSpeed: Double = from.minSpeed

  /** The fastest speed the axis starts at. */
  public var maxSpeed: Double = from.maxSpeed

  /** The farthest the axis moves. */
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
 * An eased glide for one axis's momentum, as Android's `OverScroller` flings. Speeds and distances
 * use the axis's unit; see [GestureMomentum].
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

  /** The fastest speed the axis starts at. */
  public var maxSpeed: Double = from.maxSpeed

  /** The farthest the axis moves. */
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
