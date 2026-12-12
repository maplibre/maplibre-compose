package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.map.MapOptionsDsl

/**
 * Interactive rubber-band and spring-back parameters for a single camera axis.
 *
 * Setting [maxOverscroll] to `0.0` (such as [None]) disables elasticity on that axis so interactive
 * gestures stop hard at the resting limit.
 *
 * @property maxOverscroll Asymptotic maximum overscroll past a resting limit: zoom levels for zoom,
 *   degrees for pitch and bearing, and dp for pan. Must be finite and nonnegative. `0.0` disables
 *   elasticity on this axis.
 * @property resistance Initial rubber-band slope at the resting limit, in `0..1`. Lower values feel
 *   stiffer. Must be positive when [maxOverscroll] is positive.
 * @property response Natural period of the return spring. Must be finite and positive when
 *   [maxOverscroll] is positive.
 * @property dampingRatio Damping ratio of the return spring (`1.0` = critically damped, `< 1.0` =
 *   underdamped, `> 1.0` = overdamped). Must be finite and nonnegative, and positive when
 *   [maxOverscroll] is positive.
 * @throws IllegalArgumentException if any parameter violates its constraints.
 */
@Immutable
public data class AxisElasticity
internal constructor(
  public val maxOverscroll: Double,
  public val resistance: Double,
  public val response: Duration,
  public val dampingRatio: Double,
) {
  private constructor(
    builder: Builder,
  ) : this(
    builder.maxOverscroll,
    builder.resistance,
    builder.response,
    builder.dampingRatio,
  )

  /** Edits [from]; omitted settings inherit. */
  public constructor(
    from: AxisElasticity = None,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  init {
    require(maxOverscroll.isFinite() && maxOverscroll >= 0.0) {
      "maxOverscroll must be finite and nonnegative, was $maxOverscroll"
    }
    require(resistance.isFinite() && resistance in 0.0..1.0) {
      "resistance must be finite and in 0..1, was $resistance"
    }
    require(dampingRatio.isFinite() && dampingRatio >= 0.0) {
      "dampingRatio must be finite and nonnegative, was $dampingRatio"
    }
    if (maxOverscroll > 0.0) {
      require(resistance > 0.0) {
        "resistance must be positive when maxOverscroll is positive, was $resistance"
      }
      require(response.isPositive() && response.isFinite()) {
        "response must be finite and positive when maxOverscroll is positive, was $response"
      }
      require(dampingRatio > 0.0) {
        "dampingRatio must be positive when maxOverscroll is positive, was $dampingRatio"
      }
    }
  }

  /** Mutable builder for [AxisElasticity]. */
  @MapOptionsDsl
  public class Builder internal constructor(from: AxisElasticity) {
    /** See [AxisElasticity.maxOverscroll]. */
    public var maxOverscroll: Double = from.maxOverscroll

    /** See [AxisElasticity.resistance]. */
    public var resistance: Double = from.resistance

    /** See [AxisElasticity.response]. */
    public var response: Duration = from.response

    /** See [AxisElasticity.dampingRatio]. */
    public var dampingRatio: Double = from.dampingRatio
  }

  public companion object {
    /** Disabled elasticity: interactive gestures stop hard at the resting limit. */
    public val None: AxisElasticity =
      AxisElasticity(
        maxOverscroll = 0.0,
        resistance = 0.55,
        response = 320.milliseconds,
        dampingRatio = 1.0,
      )
  }
}

/**
 * Interactive rubber-band and spring-back configuration for zoom, pitch, locked bearing, and 2D
 * pan/bounds limits.
 *
 * Units follow each axis: zoom levels for [zoom], degrees for [pitch] and [bearing], and dp for
 * [pan]. [Standard] is the engine default; [None] disables elasticity on every axis so gestures
 * stop hard at every limit.
 *
 * @property zoom Rubber-band and spring-back parameters for zoom limits, in zoom levels.
 * @property pitch Rubber-band and spring-back parameters for pitch limits, in degrees.
 * @property bearing Rubber-band and spring-back parameters for locked bearing limits, in degrees.
 * @property pan Rubber-band and spring-back parameters for 2D pan and bounds limits, in dp.
 */
@Immutable
public data class CameraElasticity
private constructor(
  public val zoom: AxisElasticity,
  public val pitch: AxisElasticity,
  public val bearing: AxisElasticity,
  public val pan: AxisElasticity,
) {
  private constructor(
    builder: Builder,
  ) : this(builder.zoom, builder.pitch, builder.bearing, builder.pan)

  /** Edits [from]; omitted settings inherit. */
  public constructor(
    from: CameraElasticity = Standard,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  /** Mutable builder for [CameraElasticity]. */
  @MapOptionsDsl
  public class Builder internal constructor(from: CameraElasticity) {
    /** See [CameraElasticity.zoom]. */
    public var zoom: AxisElasticity = from.zoom

    /** See [CameraElasticity.pitch]. */
    public var pitch: AxisElasticity = from.pitch

    /** See [CameraElasticity.bearing]. */
    public var bearing: AxisElasticity = from.bearing

    /** See [CameraElasticity.pan]. */
    public var pan: AxisElasticity = from.pan

    /** Edits [zoom] elasticity in place. */
    public fun zoom(block: AxisElasticity.Builder.() -> Unit) {
      zoom = AxisElasticity(from = zoom, block = block)
    }

    /** Edits [pitch] elasticity in place. */
    public fun pitch(block: AxisElasticity.Builder.() -> Unit) {
      pitch = AxisElasticity(from = pitch, block = block)
    }

    /** Edits [bearing] elasticity in place. */
    public fun bearing(block: AxisElasticity.Builder.() -> Unit) {
      bearing = AxisElasticity(from = bearing, block = block)
    }

    /** Edits [pan] elasticity in place. */
    public fun pan(block: AxisElasticity.Builder.() -> Unit) {
      pan = AxisElasticity(from = pan, block = block)
    }
  }

  public companion object {
    private val DefaultResponse = 320.milliseconds

    /**
     * The engine default elasticity: zoom `0.75` levels (`0.55` resistance), pitch `12°` (`0.50`),
     * bearing `15°` (`0.45`), and pan `120` dp (`0.55`), each with a critically damped `320 ms`
     * return spring.
     */
    public val Standard: CameraElasticity =
      CameraElasticity(
        zoom = AxisElasticity(0.75, 0.55, DefaultResponse, 1.0),
        pitch = AxisElasticity(12.0, 0.50, DefaultResponse, 1.0),
        bearing = AxisElasticity(15.0, 0.45, DefaultResponse, 1.0),
        pan = AxisElasticity(120.0, 0.55, DefaultResponse, 1.0),
      )

    /** Disables elasticity on every axis so gestures stop hard at resting limits. */
    public val None: CameraElasticity =
      CameraElasticity(
        zoom = AxisElasticity.None,
        pitch = AxisElasticity.None,
        bearing = AxisElasticity.None,
        pan = AxisElasticity.None,
      )
  }
}
