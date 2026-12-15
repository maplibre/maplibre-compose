package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import kotlin.time.Duration
import org.maplibre.compose.interaction.internal.requireNonnegativeFinite

/**
 * Target values of the zoom, rotation, or pitch axis that gestures prefer: resistance near them
 * while a gesture moves the axis, and settling on them after it.
 *
 * Targets lie every [spacing] from [offset], in the axis's unit: zoom levels for zoom, and degrees
 * for rotation and pitch. Rotation targets lie within one 360° turn from [offset]. Programmatic
 * camera movement is unaffected.
 *
 * @property spacing Positive distance between neighboring targets.
 * @property offset One target; the others lie every [spacing] from it.
 * @property resistance Magnetic resistance near the targets while a continuous gesture moves the
 *   axis.
 * @property snap Settling on the nearest target once input and its momentum end.
 */
@Immutable
public data class GestureDetent
internal constructor(
  public val spacing: Double,
  public val offset: Double,
  public val resistance: DetentResistance,
  public val snap: DetentSnap,
) {
  /**
   * Mutable builder for [GestureDetent].
   *
   * Building throws [IllegalArgumentException] unless [spacing] is positive and finite and [offset]
   * is finite.
   */
  @MapInteractionDsl
  public class Builder internal constructor(from: GestureDetent) {
    /** Positive distance between neighboring targets. */
    public var spacing: Double = from.spacing

    /** One target; the others lie every [spacing] from it. */
    public var offset: Double = from.offset

    private var resistance = from.resistance
    private var snap = from.snap

    /**
     * Configures magnetic resistance near the targets. Entering this block turns resistance on
     * unless the block sets [DetentResistance.Builder.enabled] to false.
     */
    public fun resistance(block: DetentResistance.Builder.() -> Unit = {}) {
      resistance = DetentResistance.Builder(resistance).apply(block).build()
    }

    /**
     * Configures settling on the nearest target. Entering this block turns settling on unless the
     * block sets [DetentSnap.Builder.enabled] to false.
     */
    public fun snap(block: DetentSnap.Builder.() -> Unit = {}) {
      snap = DetentSnap.Builder(snap).apply(block).build()
    }

    internal fun build(): GestureDetent {
      require(spacing.isFinite() && spacing > 0.0) {
        "spacing must be positive and finite, was $spacing"
      }
      require(offset.isFinite()) { "offset must be finite, was $offset" }
      return GestureDetent(spacing, offset, resistance, snap)
    }
  }
}

/**
 * Magnetic resistance near the targets of a [GestureDetent] while a continuous gesture actively
 * moves the axis.
 *
 * Inside `±width` of each target, movement slows smoothly down to `1 - strength` at the target (`0`
 * is pass-through, `1` reaches zero slope at the target) with no jump on entry or exit.
 *
 * @property enabled Whether resistance is active.
 * @property width Nonnegative half-width of the well on each side of a target, in the axis's unit.
 * @property strength Resistance at the center of the well, in `0..1`.
 */
@Immutable
public data class DetentResistance
internal constructor(
  public val enabled: Boolean,
  public val width: Double,
  public val strength: Double,
) {
  /**
   * Mutable builder for [DetentResistance].
   *
   * Building throws [IllegalArgumentException] unless [width] is finite and nonnegative and
   * [strength] is finite and in `0..1`.
   */
  @MapInteractionDsl
  public class Builder internal constructor(from: DetentResistance) {
    /** Whether resistance is active. */
    public var enabled: Boolean = true

    /** Nonnegative half-width of the well on each side of a target. */
    public var width: Double = from.width

    /** Resistance at the center of the well, in `0..1`. */
    public var strength: Double = from.strength

    internal fun build(): DetentResistance {
      requireNonnegativeFinite(width, "width")
      require(strength.isFinite() && strength in 0.0..1.0) {
        "strength must be finite and in 0..1, was $strength"
      }
      return DetentResistance(enabled, width, strength)
    }
  }
}

/**
 * Settling on the nearest target of a [GestureDetent] after input that changed the axis.
 *
 * Once the axis's momentum ends, or right away when the release starts none, the axis eases to the
 * nearest target over [duration] if it is within [tolerance] of it, and otherwise stays where it
 * is. Rotation takes the shorter way to the nearest target. New input or a camera command stops the
 * settling.
 *
 * @property enabled Whether settling is active.
 * @property tolerance The farthest from a target, inclusive, that the axis settles on it.
 * @property duration How long the settling takes. Zero settles at once.
 */
@Immutable
public data class DetentSnap
internal constructor(
  public val enabled: Boolean,
  public val tolerance: Double,
  public val duration: Duration,
) {
  /**
   * Mutable builder for [DetentSnap].
   *
   * Building throws [IllegalArgumentException] unless [tolerance] and [duration] are finite and
   * nonnegative.
   */
  @MapInteractionDsl
  public class Builder internal constructor(from: DetentSnap) {
    /** Whether to settle. */
    public var enabled: Boolean = true

    /** The farthest from a target, inclusive, that the axis settles on it. */
    public var tolerance: Double = from.tolerance

    /** How long the settling takes. Zero settles at once. */
    public var duration: Duration = from.duration

    internal fun build(): DetentSnap {
      requireNonnegativeFinite(tolerance, "tolerance")
      requireNonnegativeFinite(duration, "duration")
      return DetentSnap(enabled, tolerance, duration)
    }
  }
}
