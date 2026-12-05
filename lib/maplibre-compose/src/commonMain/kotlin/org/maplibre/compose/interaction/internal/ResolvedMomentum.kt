package org.maplibre.compose.interaction.internal

import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.camera.CubicBezier

/** One part's release momentum. */
internal data class Momentum(val enabled: Boolean, val decay: MomentumDecay)

/**
 * How one part's momentum slows, in the part's unit, as `mln_momentum_decay` describes it. Infinite
 * limits mean none.
 */
internal sealed interface MomentumDecay {
  val minSpeed: Double
  val maxDistance: Double

  data class Friction(
    val halfLife: Duration,
    val stopSpeed: Double,
    override val minSpeed: Double,
    val maxSpeed: Double,
    override val maxDistance: Double,
  ) : MomentumDecay

  /** An eased glide, as `mln_momentum_decay`'s curve model describes it. */
  data class Curve(
    val referenceSpeed: Double,
    val duration: Duration,
    val durationExponent: Double,
    val easing: CubicBezier,
    override val minSpeed: Double,
    val maxSpeed: Double,
    override val maxDistance: Double,
  ) : MomentumDecay
}

/**
 * The defaults that `mln_gesture_options` documents. Android pans ease along Android's own fling
 * instead; see [PlatformPanDecay].
 */
internal object MomentumDefaults {
  private val HalfLife = 140.milliseconds

  /** Android's fling, as `mln_momentum_decay` documents its curve model's defaults. */
  val AndroidFling =
    MomentumDecay.Curve(
      referenceSpeed = 1000.0,
      duration = 555182.microseconds,
      durationExponent = 0.7362676,
      easing = CubicBezier(0.175, 0.5, 0.35, 1.0),
      minSpeed = 50.0,
      maxSpeed = 8000.0,
      maxDistance = Double.POSITIVE_INFINITY,
    )

  val PanFriction =
    MomentumDecay.Friction(HalfLife, 10.0, 200.0, 10_000.0, Double.POSITIVE_INFINITY)
  val ZoomFriction = MomentumDecay.Friction(HalfLife, 0.01, 0.0, Double.POSITIVE_INFINITY, 2.5)
  val BearingFriction =
    MomentumDecay.Friction(HalfLife, 1.0, 60.0, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)
  val PitchFriction =
    MomentumDecay.Friction(HalfLife, 1.0, 5.0, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)

  private val SnapDuration = 300.milliseconds
  val ZoomSnapping = Snapping(false, 1.0, 0.0, 0.5, SnapDuration)
  val BearingSnapping = Snapping(true, 360.0, 0.0, 7.0, SnapDuration)
  val PitchSnapping = Snapping(false, 90.0, 0.0, 7.0, SnapDuration)
}

/** How pans slow on this platform by default. */
internal expect val PlatformPanDecay: MomentumDecay

/**
 * Where a part settles after input that changed it, as `mln_momentum_snap` describes it: on the
 * nearest of the targets every [spacing] from [offset], when it is within [tolerance].
 */
internal data class Snapping(
  val enabled: Boolean,
  val spacing: Double,
  val offset: Double,
  val tolerance: Double,
  val duration: Duration,
)
