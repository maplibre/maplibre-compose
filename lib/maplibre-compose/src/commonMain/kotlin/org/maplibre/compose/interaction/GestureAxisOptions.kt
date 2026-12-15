package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import org.maplibre.compose.interaction.internal.MomentumDefaults

/**
 * Pan permission, release momentum, limit elasticity, and globe panning mode.
 *
 * @property enabled Whether gestures may pan the map.
 * @property momentum How a pan keeps moving after release, in dp and dp per second.
 * @property elasticity Rubber-band and spring-back behavior against pan and bounds limits, in dp.
 * @property globeMode How pan, fling, and anchored zoom gestures move the camera on a globe.
 */
@Immutable
public data class PanGestureOptions
internal constructor(
  public val enabled: Boolean,
  public val momentum: GestureMomentum,
  public val elasticity: GestureElasticity,
  public val globeMode: GlobePanMode,
) {
  /** Mutable builder for [PanGestureOptions]. */
  @MapInteractionDsl
  public class Builder internal constructor(from: PanGestureOptions) {
    /** Whether gestures may pan the map. */
    public var enabled: Boolean = from.enabled

    /** How pan, fling, and anchored zoom gestures move the camera on a globe. */
    public var globeMode: GlobePanMode = from.globeMode

    private val momentum = GestureMomentum.Builder(from.momentum, MomentumDefaults.PanFriction)
    private var elasticity = from.elasticity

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

    /**
     * Configures rubber-band overscroll and spring-back when pan gestures push against bounds or
     * poles, in dp.
     */
    public fun elasticity(block: GestureElasticity.Builder.() -> Unit) {
      elasticity = GestureElasticity.Builder(elasticity).apply(block).build()
    }

    internal fun build(): PanGestureOptions =
      PanGestureOptions(enabled, momentum.build(), elasticity, globeMode)
  }
}

/**
 * Permission, release momentum, settling, magnetic detents, limit elasticity, and haptic notches
 * for the zoom, rotation, or pitch axis.
 *
 * @property enabled Whether gestures may move this axis.
 * @property momentum How this axis keeps moving after release.
 * @property snapping Whether this axis settles on a target of [detent] after input and its
 *   momentum end.
 * @property haptics Haptic notches triggered while gestures move this axis.
 * @property detent Target values of this axis, and the magnetic resistance felt around them during
 *   active continuous gestures.
 * @property elasticity Rubber-band and spring-back behavior when gestures push past resting limits.
 */
@Immutable
public data class AxisGestureOptions
internal constructor(
  public val enabled: Boolean,
  public val momentum: GestureMomentum,
  public val snapping: GestureSnapping,
  public val haptics: List<HapticNotch>,
  public val detent: GestureDetent,
  public val elasticity: GestureElasticity,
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
    private var detent = from.detent
    private var elasticity = from.elasticity

    /** Configures how this axis keeps moving after a gesture release. */
    public fun momentum(block: GestureMomentum.Builder.() -> Unit) {
      momentum.apply(block)
    }

    /**
     * Configures whether this axis settles on a target of its [detent] after gesture input and its
     * momentum end. Entering this block enables snapping unless the block sets `enabled = false`.
     * Programmatic camera movement is unaffected.
     */
    public fun snapping(block: GestureSnapping.Builder.() -> Unit = {}) {
      snapping = GestureSnapping.Builder(snapping).apply(block).build()
    }

    /**
     * Configures this axis's target values, where [snapping] settles, and the magnetic resistance
     * around them while a continuous gesture actively moves this axis. Entering this block enables
     * the resistance unless the block sets `enabled = false`.
     * Programmatic camera movement is unaffected.
     */
    public fun detent(block: GestureDetent.Builder.() -> Unit = {}) {
      detent = GestureDetent.Builder(detent).apply(block).build()
    }

    /**
     * Configures rubber-band overscroll and spring-back when gestures push this axis past its
     * resting limits.
     */
    public fun elasticity(block: GestureElasticity.Builder.() -> Unit) {
      elasticity = GestureElasticity.Builder(elasticity).apply(block).build()
    }

    /**
     * Replaces the axis's haptic notches; an empty block disables feedback. Runs while a gesture
     * moves this axis, according to each notch's [HapticNotch.trigger], but not for programmatic
     * camera changes.
     *
     * @throws IllegalArgumentException if the block adds more than [HapticsBuilder.MaxNotches]
     *   notches.
     */
    public fun haptics(block: HapticsBuilder.() -> Unit) {
      haptics = HapticsBuilder().apply(block).build()
    }

    internal fun build(): AxisGestureOptions =
      AxisGestureOptions(enabled, momentum.build(), snapping, haptics, detent, elasticity)
  }
}
