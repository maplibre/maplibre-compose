package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType

/**
 * When a [HapticNotch] plays feedback as gestures move an axis.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface HapticNotchTrigger {
  /** Fires only while pointers or deltas actively move the camera. */
  public data object Active : HapticNotchTrigger

  /** Fires during active input and during post-release momentum glide, snap, or spring settling. */
  public data object ActiveAndMomentum : HapticNotchTrigger
}

/**
 * Keeps [HapticNotchTrigger] open: callers' `when` needs an `else` branch. The library never
 * reports it.
 */
internal data object UnspecifiedHapticNotchTrigger : HapticNotchTrigger

/**
 * A periodic camera value where a gesture plays haptic feedback.
 *
 * Notches lie every [spacing] from [offset] in the axis's unit (zoom levels for zoom, degrees for
 * rotation and pitch). Bearing notches wrap around the 360° circle.
 *
 * @property spacing Distance between neighboring notches, in the axis's unit.
 * @property offset One notch value; the others lie every [spacing] from it.
 * @property type Feedback played when a gesture moves to or across a notch.
 * @property trigger Whether feedback plays only during active input or also during momentum and
 *   settling.
 */
@Immutable
public data class HapticNotch
internal constructor(
  public val spacing: Double,
  public val offset: Double,
  public val type: HapticFeedbackType,
  public val trigger: HapticNotchTrigger = HapticNotchTrigger.Active,
)

/**
 * Haptic notches while a gesture moves an axis, independent of [GestureDetent] and
 * [GestureSnapping]. An axis has at most [MaxNotches] notches.
 *
 * Runs while a gesture moves the axis, according to each notch's [HapticNotch.trigger], but not for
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
    trigger: HapticNotchTrigger = HapticNotchTrigger.Active,
  ) {
    require(spacing.isFinite() && spacing > 0.0) {
      "spacing must be positive and finite, was $spacing"
    }
    require(offset.isFinite()) { "offset must be finite, was $offset" }
    notches += HapticNotch(spacing, offset, type, trigger)
  }

  internal fun build(): List<HapticNotch> {
    require(notches.size <= MaxNotches) {
      "An axis has at most $MaxNotches haptic notches, was ${notches.size}"
    }
    return notches.toList()
  }

  public companion object {
    /** The most notches that one axis can have. */
    public const val MaxNotches: Int = 8
  }
}
