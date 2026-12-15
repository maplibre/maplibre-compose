package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import kotlin.time.Duration
import org.maplibre.compose.interaction.internal.requireNonnegativeFinite

/**
 * Whether the zoom, rotation, or pitch settles on a target of the axis's [GestureDetent] after input
 * that changed it.
 *
 * Once the axis's momentum ends, or right away when the release starts none, the axis eases to the
 * nearest target over [duration] if it is within [tolerance] of it, and otherwise stays where it
 * is. Rotation takes the shorter way to the nearest target. Settling uses the detent's targets
 * whether or not its resistance is [enabled][GestureDetent.enabled].
 *
 * New input or a camera command stops the settling. Programmatic camera movement is unaffected.
 *
 * @property enabled Whether settling is active.
 * @property tolerance The farthest from a target, inclusive, that the axis settles on it.
 * @property duration How long the settling takes. Zero settles at once.
 */
@Immutable
public data class GestureSnapping
internal constructor(
  public val enabled: Boolean,
  public val tolerance: Double,
  public val duration: Duration,
) {
  /**
   * Mutable builder for [GestureSnapping].
   *
   * Entering a snapping block turns snapping on unless the block sets [enabled] to false. Building
   * throws [IllegalArgumentException] unless [tolerance] and [duration] are finite and nonnegative.
   */
  @MapInteractionDsl
  public class Builder internal constructor(from: GestureSnapping) {
    /** Whether to settle. */
    public var enabled: Boolean = true

    /** The farthest from a target, inclusive, that the axis settles on it. */
    public var tolerance: Double = from.tolerance

    /** How long the settling takes. Zero settles at once. */
    public var duration: Duration = from.duration

    internal fun build(): GestureSnapping {
      requireNonnegativeFinite(tolerance, "tolerance")
      requireNonnegativeFinite(duration, "duration")
      return GestureSnapping(enabled, tolerance, duration)
    }
  }
}
