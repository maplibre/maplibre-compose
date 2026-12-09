package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import org.maplibre.compose.interaction.internal.MomentumDefaults

/**
 * Pan permission and release momentum.
 *
 * @property enabled Whether gestures may pan the map.
 * @property momentum How a pan keeps moving after release, in dp and dp per second.
 */
@Immutable
public data class PanGestureOptions
internal constructor(public val enabled: Boolean, public val momentum: GestureMomentum) {
  /** Mutable builder for [PanGestureOptions]. */
  @MapInteractionDsl
  public class Builder internal constructor(from: PanGestureOptions) {
    /** Whether gestures may pan the map. */
    public var enabled: Boolean = from.enabled

    private val momentum = GestureMomentum.Builder(from.momentum, MomentumDefaults.PanFriction)

    /**
     * Configures how a pan keeps moving the map's content after release, in dp and dp per second.
     * On a tilted map, the content moves the same distance on the screen in every direction.
     *
     * On Android, pans glide along Android's fling, the defaults of
     * [GestureMomentum.Builder.curve], and need a release of at least 50 dp per second. Elsewhere,
     * they slow by friction with a half-life of 140 ms, stop at 10 dp per second, need a release of
     * at least 200, and count a release faster than 10,000 as 10,000.
     */
    public fun momentum(block: GestureMomentum.Builder.() -> Unit) {
      momentum.apply(block)
    }

    internal fun build(): PanGestureOptions = PanGestureOptions(enabled, momentum.build())
  }
}

/**
 * Permission, release momentum, settling, and haptic notches for the zoom, rotation, or pitch axis.
 *
 * @property enabled Whether gestures may move this axis.
 * @property momentum How this axis keeps moving after release.
 * @property snapping Where this axis settles after input and its momentum end.
 * @property haptics Haptic notches triggered while gestures move this axis.
 */
@Immutable
public data class AxisGestureOptions
internal constructor(
  public val enabled: Boolean,
  public val momentum: GestureMomentum,
  public val snapping: GestureSnapping,
  public val haptics: List<HapticNotch>,
) {
  /** Mutable builder for [AxisGestureOptions]. */
  @MapInteractionDsl
  public class Builder
  internal constructor(from: AxisGestureOptions, defaultFriction: MomentumDecay.Friction) {
    /** Whether gestures may move this axis. */
    public var enabled: Boolean = from.enabled

    private val momentum = GestureMomentum.Builder(from.momentum, defaultFriction)
    private var snapping = from.snapping
    private var haptics = from.haptics

    /** Configures how this axis keeps moving after a gesture release. */
    public fun momentum(block: GestureMomentum.Builder.() -> Unit) {
      momentum.apply(block)
    }

    /**
     * Configures where this axis settles after gesture input and its momentum end. Entering this
     * block enables snapping unless the block sets `enabled = false`. Programmatic camera movement
     * is unaffected.
     */
    public fun snapping(block: GestureSnapping.Builder.() -> Unit = {}) {
      snapping = GestureSnapping.Builder(snapping).apply(block).build()
    }

    /**
     * Replaces the axis's haptic notches; an empty block disables feedback. Runs while a gesture
     * moves this axis, including its momentum and settling, but not for programmatic camera
     * changes.
     */
    public fun haptics(block: HapticsBuilder.() -> Unit) {
      haptics = HapticsBuilder().apply(block).build()
    }

    internal fun build(): AxisGestureOptions =
      AxisGestureOptions(enabled, momentum.build(), snapping, haptics)
  }
}
