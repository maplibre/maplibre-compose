package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import org.maplibre.compose.interaction.internal.requireNonnegativeFinite

/**
 * Target values of an axis, with magnetic resistance around them while a continuous gesture
 * actively moves the axis. [GestureSnapping] settles on the same targets.
 *
 * Targets lie every [spacing] from [offset], in the axis's unit: zoom levels for zoom, and degrees
 * for rotation and pitch. Rotation targets lie within one 360° turn from [offset].
 *
 * Inside `±width` of each target, movement slows smoothly down to `1 - strength` at the target (`0`
 * is pass-through, `1` reaches zero slope at the target) with no jump on entry or exit.
 *
 * @property enabled Whether magnetic resistance is active. The targets stay in use for
 *   [GestureSnapping] either way.
 * @property spacing Positive distance between neighboring detent targets.
 * @property offset One target; the others lie every [spacing] from it.
 * @property width Nonnegative half-width of the magnetic well on each side of a target.
 * @property strength Resistance at the center of the well, in `0..1`.
 */
@Immutable
public data class GestureDetent
internal constructor(
  public val enabled: Boolean,
  public val spacing: Double,
  public val offset: Double,
  public val width: Double,
  public val strength: Double,
) {
  /**
   * Mutable builder for [GestureDetent].
   *
   * Entering a detent block turns detents on unless the block sets [enabled] to false. Building
   * throws [IllegalArgumentException] unless [spacing] is positive and finite, [offset] is finite,
   * [width] is finite and nonnegative, and [strength] is finite and in `0..1`.
   */
  @MapInteractionDsl
  public class Builder internal constructor(from: GestureDetent) {
    /** Whether magnetic resistance is active. */
    public var enabled: Boolean = true

    /** Positive distance between neighboring targets. */
    public var spacing: Double = from.spacing

    /** One target; the others lie every [spacing] from it. */
    public var offset: Double = from.offset

    /** Nonnegative half-width of the well on each side of a target. */
    public var width: Double = from.width

    /** Resistance at the center of the well, in `0..1`. */
    public var strength: Double = from.strength

    internal fun build(): GestureDetent {
      require(spacing.isFinite() && spacing > 0.0) {
        "spacing must be positive and finite, was $spacing"
      }
      require(offset.isFinite()) { "offset must be finite, was $offset" }
      requireNonnegativeFinite(width, "width")
      require(strength.isFinite() && strength in 0.0..1.0) {
        "strength must be finite and in 0..1, was $strength"
      }
      return GestureDetent(enabled, spacing, offset, width, strength)
    }
  }
}
