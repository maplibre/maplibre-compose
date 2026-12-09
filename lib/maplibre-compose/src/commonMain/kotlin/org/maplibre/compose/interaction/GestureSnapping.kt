package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import kotlin.time.Duration
import org.maplibre.compose.interaction.internal.requireNonnegativeFinite

/**
 * Where the zoom, rotation, or pitch settles after input that changed it.
 *
 * Targets lie every [spacing] from [offset], in the axis's unit: zoom levels for zoom, and degrees
 * for rotation and pitch. Rotation targets wrap around the circle, and rotation takes the shorter
 * way to the nearest one. Once the axis's momentum ends, or right away when the release starts
 * none, the axis eases to the nearest target over [duration] if it is within [tolerance] of it, and
 * otherwise stays where it is.
 *
 * New input or a camera command stops the settling. Programmatic camera movement is unaffected.
 *
 * @property enabled Whether settling is active.
 * @property spacing The distance between neighboring targets.
 * @property offset One target; the others lie every [spacing] from it.
 * @property tolerance The farthest from a target, inclusive, that the axis settles on it.
 * @property duration How long the settling takes. Zero settles at once.
 */
@Immutable
public data class GestureSnapping
internal constructor(
  public val enabled: Boolean,
  public val spacing: Double,
  public val offset: Double,
  public val tolerance: Double,
  public val duration: Duration,
) {
  /**
   * Mutable builder for [GestureSnapping].
   *
   * Entering a snapping block turns snapping on unless the block sets [enabled] to false. Building
   * throws [IllegalArgumentException] unless [spacing] is positive and finite, [offset] is finite,
   * and [tolerance] and [duration] are finite and nonnegative.
   */
  @MapInteractionDsl
  public class Builder internal constructor(from: GestureSnapping) {
    /** Whether to settle. */
    public var enabled: Boolean = true

    /** The distance between neighboring targets. */
    public var spacing: Double = from.spacing

    /** One target; the others lie every [spacing] from it. */
    public var offset: Double = from.offset

    /** The farthest from a target, inclusive, that the axis settles on it. */
    public var tolerance: Double = from.tolerance

    /** How long the settling takes. Zero settles at once. */
    public var duration: Duration = from.duration

    internal fun build(): GestureSnapping {
      require(spacing.isFinite() && spacing > 0.0) {
        "spacing must be positive and finite, was $spacing"
      }
      require(offset.isFinite()) { "offset must be finite, was $offset" }
      requireNonnegativeFinite(tolerance, "tolerance")
      requireNonnegativeFinite(duration, "duration")
      return GestureSnapping(enabled, spacing, offset, tolerance, duration)
    }
  }
}
