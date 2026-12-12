package org.maplibre.compose.interaction.internal

import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.camera.CubicBezier
import org.maplibre.compose.interaction.GestureDetent
import org.maplibre.compose.interaction.GestureElasticity
import org.maplibre.compose.interaction.GestureSnapping
import org.maplibre.compose.interaction.MomentumDecay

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
  val ZoomSnapping = GestureSnapping(false, 1.0, 0.0, 0.5, SnapDuration)
  val BearingSnapping = GestureSnapping(true, 360.0, 0.0, 7.0, SnapDuration)
  val PitchSnapping = GestureSnapping(false, 90.0, 0.0, 7.0, SnapDuration)

  val ZoomDetent = GestureDetent(false, 1.0, 0.0, 0.15, 0.5)
  val BearingDetent = GestureDetent(true, 360.0, 0.0, 12.0, 0.5)
  val PitchDetent = GestureDetent(false, 90.0, 0.0, 10.0, 0.5)

  private val ElasticityResponse = 320.milliseconds
  val PanElasticity = GestureElasticity(true, 120.0, 0.55, ElasticityResponse, 1.0)
  val ZoomElasticity = GestureElasticity(true, 0.75, 0.55, ElasticityResponse, 1.0)
  val BearingElasticity = GestureElasticity(true, 15.0, 0.45, ElasticityResponse, 1.0)
  val PitchElasticity = GestureElasticity(true, 12.0, 0.50, ElasticityResponse, 1.0)
}

/** How pans slow on this platform by default. */
internal expect val PlatformPanDecay: MomentumDecay
