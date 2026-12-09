package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType

/**
 * A periodic camera value where a gesture plays haptic feedback.
 *
 * Notches lie every [spacing] from [offset] in the axis's unit (zoom levels for zoom, degrees for
 * rotation and pitch). Bearing notches wrap around the 360° circle.
 *
 * @property spacing Distance between neighboring notches, in the axis's unit.
 * @property offset One notch value; the others lie every [spacing] from it.
 * @property type Feedback played when a gesture moves to or across a notch.
 */
@Immutable
public data class HapticNotch
internal constructor(
  public val spacing: Double,
  public val offset: Double,
  public val type: HapticFeedbackType,
)

/**
 * Haptic notches while a gesture moves an axis, independent of [GestureSnapping].
 *
 * Runs while a gesture moves the axis, including its momentum and settling, but not for
 * programmatic camera changes. Uses [androidx.compose.ui.platform.LocalHapticFeedback], except
 * macOS, which plays the trackpad alignment pattern.
 */
@MapInteractionDsl
public class HapticsBuilder internal constructor() {
  private val notches = mutableListOf<HapticNotch>()

  /**
   * Performs [type] near or across values every [spacing] from [offset], in the axis's unit.
   * Overlapping notches produce one event, using the type of the notch added first. Feedback
   * requires moving away before re-entry and is rate limited during fast movement. Starting at a
   * notch is silent; crossings between input samples still produce feedback.
   *
   * @throws IllegalArgumentException unless [spacing] is positive and finite and [offset] is
   *   finite.
   */
  public fun notch(
    spacing: Double,
    offset: Double = 0.0,
    type: HapticFeedbackType = HapticFeedbackType.SegmentTick,
  ) {
    require(spacing.isFinite() && spacing > 0.0) {
      "spacing must be positive and finite, was $spacing"
    }
    require(offset.isFinite()) { "offset must be finite, was $offset" }
    notches += HapticNotch(spacing, offset, type)
  }

  internal fun build(): List<HapticNotch> = notches.toList()
}
