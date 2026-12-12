package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.interaction.internal.requireNonnegativeFinite

/**
 * Interactive rubber-band and spring-back behavior when gestures push an axis past its resting
 * limit.
 *
 * [maxOverscroll] uses the axis's unit: dp for pan, zoom levels for zoom, and degrees for rotation
 * and pitch. When [enabled] is false or [maxOverscroll] is `0.0`, gestures stop hard at the resting
 * limit.
 *
 * @property enabled Whether rubber-band overscroll and spring-back are active on this axis.
 * @property maxOverscroll Asymptotic maximum overscroll past a resting limit, in the axis's unit.
 * @property resistance Initial rubber-band slope at the resting limit, in `0..1`. Lower values feel
 *   stiffer.
 * @property response Natural period of the return spring.
 * @property dampingRatio Damping ratio of the return spring (`1.0` = critically damped, `< 1.0` =
 *   underdamped, `> 1.0` = overdamped).
 */
@Immutable
public data class GestureElasticity
internal constructor(
  public val enabled: Boolean,
  public val maxOverscroll: Double,
  public val resistance: Double,
  public val response: Duration,
  public val dampingRatio: Double,
) {
  /**
   * Mutable builder for [GestureElasticity].
   *
   * Building throws [IllegalArgumentException] unless [maxOverscroll] is finite and nonnegative,
   * [resistance] is finite and in `0..1` (positive when [enabled] and [maxOverscroll] is positive),
   * [response] is finite and at least `1.milliseconds` when [enabled] and [maxOverscroll] is
   * positive, and [dampingRatio] is finite and nonnegative (positive when [enabled] and
   * [maxOverscroll] is positive).
   */
  @MapInteractionDsl
  public class Builder internal constructor(from: GestureElasticity) {
    /** Whether rubber-band overscroll and spring-back are active on this axis. */
    public var enabled: Boolean = from.enabled

    /** Asymptotic maximum overscroll past a resting limit, in the axis's unit. */
    public var maxOverscroll: Double = from.maxOverscroll

    /** Initial rubber-band slope at the resting limit, in `0..1`. Lower values feel stiffer. */
    public var resistance: Double = from.resistance

    /** Natural period of the return spring. */
    public var response: Duration = from.response

    /**
     * Damping ratio of the return spring (`1.0` = critically damped, `< 1.0` = underdamped, `> 1.0`
     * = overdamped).
     */
    public var dampingRatio: Double = from.dampingRatio

    internal fun build(): GestureElasticity {
      requireNonnegativeFinite(maxOverscroll, "maxOverscroll")
      require(resistance.isFinite() && resistance in 0.0..1.0) {
        "resistance must be finite and in 0..1, was $resistance"
      }
      requireNonnegativeFinite(dampingRatio, "dampingRatio")
      if (enabled && maxOverscroll > 0.0) {
        require(resistance > 0.0) {
          "resistance must be positive when enabled and maxOverscroll is positive, was $resistance"
        }
        require(response.isFinite() && response >= 1.milliseconds) {
          "response must be finite and at least 1 ms when enabled and maxOverscroll is positive, was $response"
        }
        require(dampingRatio > 0.0) {
          "dampingRatio must be positive when enabled and maxOverscroll is positive, was $dampingRatio"
        }
      }
      return GestureElasticity(enabled, maxOverscroll, resistance, response, dampingRatio)
    }
  }
}
