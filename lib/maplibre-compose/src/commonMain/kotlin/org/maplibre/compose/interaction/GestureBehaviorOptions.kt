package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.interaction.internal.requireFinite
import org.maplibre.compose.interaction.internal.requireNonnegativeFinite

/**
 * How single-pointer drags move the camera.
 *
 * Primary drags pan the map, while secondary mouse drags and Ctrl+drags rotate and tilt it.
 *
 * @property panEnabled Whether single-pointer pan drags pan the map.
 * @property rotateDegreesPerDp Degrees of bearing per dp of rightward rotate drag.
 * @property pitchDegreesPerDp Degrees of pitch per dp of downward rotate drag; negative tilts up as
 *   the pointer drags up.
 * @property rotateAnchor Point held fixed while a rotate drag turns or tilts the map.
 */
@Immutable
public data class DragGestureOptions
internal constructor(
  public val panEnabled: Boolean = true,
  public val rotateDegreesPerDp: Double = 0.5,
  public val pitchDegreesPerDp: Double = -0.5,
  public val rotateAnchor: GestureAnchor = GestureAnchor.CameraCenter,
) {
  /**
   * Mutable builder for [DragGestureOptions].
   *
   * Building throws [IllegalArgumentException] unless [rotateDegreesPerDp] and [pitchDegreesPerDp]
   * are finite.
   */
  @MapInteractionDsl
  public class Builder internal constructor(from: DragGestureOptions) {
    /** Whether single-pointer pan drags pan the map. */
    public var panEnabled: Boolean = from.panEnabled

    /** Degrees of bearing per dp of rightward rotate drag. */
    public var rotateDegreesPerDp: Double = from.rotateDegreesPerDp

    /**
     * Degrees of pitch per dp of downward rotate drag; negative tilts up as the pointer drags up.
     */
    public var pitchDegreesPerDp: Double = from.pitchDegreesPerDp

    /** Point held fixed while a rotate drag turns or tilts the map. */
    public var rotateAnchor: GestureAnchor = from.rotateAnchor

    internal fun build(): DragGestureOptions {
      requireFinite(rotateDegreesPerDp, "rotateDegreesPerDp")
      requireFinite(pitchDegreesPerDp, "pitchDegreesPerDp")
      return DragGestureOptions(panEnabled, rotateDegreesPerDp, pitchDegreesPerDp, rotateAnchor)
    }
  }
}

/**
 * How two-pointer pinch, twist, and tilt gestures move the camera, and their recognition
 * thresholds.
 *
 * @property panEnabled Whether two fingers moving together pan the map.
 * @property zoomEnabled Whether spreading or closing two fingers zooms the map.
 * @property rotateEnabled Whether twisting two fingers rotates the map.
 * @property pitchEnabled Whether dragging two fingers vertically tilts the map.
 * @property rotateDuringZoom When false, a pinch does not rotate once it starts zooming.
 * @property zoomAnchor Point held fixed while a pinch zooms.
 * @property rotateAnchor Point held fixed while a pinch rotates.
 * @property pitchDegreesPerDp Degrees of pitch per dp of downward two-finger drag; negative tilts
 *   up as fingers move up.
 * @property zoomThreshold Zoom levels a pinch spreads or closes before zooming starts.
 * @property rotateThreshold Arc distance a twist travels before rotating starts.
 * @property pitchStartSlop Distance both fingers move before two-finger pitch vs pinch is decided.
 */
@Immutable
public data class PinchGestureOptions
internal constructor(
  public val panEnabled: Boolean = true,
  public val zoomEnabled: Boolean = true,
  public val rotateEnabled: Boolean = true,
  public val pitchEnabled: Boolean = true,
  public val rotateDuringZoom: Boolean = true,
  public val zoomAnchor: GestureAnchor = GestureAnchor.FocalPoint,
  public val rotateAnchor: GestureAnchor = GestureAnchor.FocalPoint,
  public val pitchDegreesPerDp: Double = -0.5,
  public val zoomThreshold: Double = 0.1,
  public val rotateThreshold: Dp = 25.dp,
  public val pitchStartSlop: Dp = 2.dp,
) {
  /**
   * Mutable builder for [PinchGestureOptions].
   *
   * Building throws [IllegalArgumentException] unless [pitchDegreesPerDp] is finite and
   * [zoomThreshold], [rotateThreshold], and [pitchStartSlop] are finite and nonnegative.
   */
  @MapInteractionDsl
  public class Builder internal constructor(from: PinchGestureOptions) {
    /** Whether two fingers moving together pan the map. */
    public var panEnabled: Boolean = from.panEnabled

    /** Whether spreading or closing two fingers zooms the map. */
    public var zoomEnabled: Boolean = from.zoomEnabled

    /** Whether twisting two fingers rotates the map. */
    public var rotateEnabled: Boolean = from.rotateEnabled

    /** Whether dragging two fingers vertically tilts the map. */
    public var pitchEnabled: Boolean = from.pitchEnabled

    /** When false, a pinch does not rotate once it starts zooming. */
    public var rotateDuringZoom: Boolean = from.rotateDuringZoom

    /** Point held fixed while a pinch zooms. */
    public var zoomAnchor: GestureAnchor = from.zoomAnchor

    /** Point held fixed while a pinch rotates. */
    public var rotateAnchor: GestureAnchor = from.rotateAnchor

    /**
     * Degrees of pitch per dp of downward two-finger drag; negative tilts up as fingers move up.
     */
    public var pitchDegreesPerDp: Double = from.pitchDegreesPerDp

    /** Zoom levels a pinch spreads or closes before zooming starts. */
    public var zoomThreshold: Double = from.zoomThreshold

    /** Arc distance a twist travels before rotating starts. */
    public var rotateThreshold: Dp = from.rotateThreshold

    /** Distance both fingers move before two-finger pitch vs pinch is decided. */
    public var pitchStartSlop: Dp = from.pitchStartSlop

    internal fun build(): PinchGestureOptions {
      requireFinite(pitchDegreesPerDp, "pitchDegreesPerDp")
      requireNonnegativeFinite(zoomThreshold, "zoomThreshold")
      requireNonnegativeFinite(rotateThreshold, "rotateThreshold")
      requireNonnegativeFinite(pitchStartSlop, "pitchStartSlop")
      return PinchGestureOptions(
        panEnabled = panEnabled,
        zoomEnabled = zoomEnabled,
        rotateEnabled = rotateEnabled,
        pitchEnabled = pitchEnabled,
        rotateDuringZoom = rotateDuringZoom,
        zoomAnchor = zoomAnchor,
        rotateAnchor = rotateAnchor,
        pitchDegreesPerDp = pitchDegreesPerDp,
        zoomThreshold = zoomThreshold,
        rotateThreshold = rotateThreshold,
        pitchStartSlop = pitchStartSlop,
      )
    }
  }
}

/**
 * How a double-tap drag (quick zoom) zooms the camera.
 *
 * @property enabled Whether a held second press after a tap zooms instead of panning.
 * @property zoomLevelsPerDp Zoom levels per dp downward; negative zooms in as the pointer moves up.
 * @property anchor Point held fixed while zooming.
 */
@Immutable
public data class QuickZoomGestureOptions
internal constructor(
  public val enabled: Boolean = true,
  public val zoomLevelsPerDp: Double = 1.0 / 128.0,
  public val anchor: GestureAnchor = GestureAnchor.CameraCenter,
) {
  /**
   * Mutable builder for [QuickZoomGestureOptions].
   *
   * Building throws [IllegalArgumentException] unless [zoomLevelsPerDp] is finite.
   */
  @MapInteractionDsl
  public class Builder internal constructor(from: QuickZoomGestureOptions) {
    /** Whether a held second press after a tap zooms instead of panning. */
    public var enabled: Boolean = from.enabled

    /** Zoom levels per dp downward; negative zooms in as the pointer moves up. */
    public var zoomLevelsPerDp: Double = from.zoomLevelsPerDp

    /** Point held fixed while zooming. */
    public var anchor: GestureAnchor = from.anchor

    internal fun build(): QuickZoomGestureOptions {
      requireFinite(zoomLevelsPerDp, "zoomLevelsPerDp")
      return QuickZoomGestureOptions(enabled, zoomLevelsPerDp, anchor)
    }
  }
}

/**
 * How a double tap or two-finger tap zooms the camera.
 *
 * When [enabled] is false on [GestureOptions.doubleTap], double taps still report
 * [MapInteractions.Builder.onDoubleClick] without zooming the camera.
 *
 * @property enabled Whether the tap zooms the camera.
 * @property zoomLevels Zoom levels added on tap; negative zooms out.
 * @property anchor Point held fixed while zooming.
 */
@Immutable
public data class TapZoomGestureOptions
internal constructor(
  public val enabled: Boolean = true,
  public val zoomLevels: Double = 1.0,
  public val anchor: GestureAnchor = GestureAnchor.FocalPoint,
) {
  /**
   * Mutable builder for [TapZoomGestureOptions].
   *
   * Building throws [IllegalArgumentException] unless [zoomLevels] is finite.
   */
  @MapInteractionDsl
  public class Builder internal constructor(from: TapZoomGestureOptions) {
    /** Whether the tap zooms the camera. */
    public var enabled: Boolean = from.enabled

    /** Zoom levels added on tap; negative zooms out. */
    public var zoomLevels: Double = from.zoomLevels

    /** Point held fixed while zooming. */
    public var anchor: GestureAnchor = from.anchor

    internal fun build(): TapZoomGestureOptions {
      requireFinite(zoomLevels, "zoomLevels")
      return TapZoomGestureOptions(enabled, zoomLevels, anchor)
    }
  }
}

/**
 * How a mouse wheel zooms the camera.
 *
 * @property anchor Point held fixed while zooming: the pointer for [GestureAnchor.FocalPoint].
 */
@Immutable
public data class ScrollGestureOptions
internal constructor(public val anchor: GestureAnchor = GestureAnchor.FocalPoint) {
  /** Mutable builder for [ScrollGestureOptions]. */
  @MapInteractionDsl
  public class Builder internal constructor(from: ScrollGestureOptions) {
    /** Point held fixed while zooming: the pointer for [GestureAnchor.FocalPoint]. */
    public var anchor: GestureAnchor = from.anchor

    internal fun build(): ScrollGestureOptions = ScrollGestureOptions(anchor)
  }
}

/**
 * How a box-zoom drag zooms the camera.
 *
 * @property enabled Whether box-zoom drags draw a box and zoom to it on release.
 * @property duration Ease duration; zero jumps immediately.
 */
@Immutable
public data class BoxZoomGestureOptions
internal constructor(
  public val enabled: Boolean = true,
  public val duration: Duration = 500.milliseconds,
) {
  /**
   * Mutable builder for [BoxZoomGestureOptions].
   *
   * Building throws [IllegalArgumentException] unless [duration] is finite and nonnegative.
   */
  @MapInteractionDsl
  public class Builder internal constructor(from: BoxZoomGestureOptions) {
    /** Whether box-zoom drags draw a box and zoom to it on release. */
    public var enabled: Boolean = from.enabled

    /** Ease duration; zero jumps immediately. */
    public var duration: Duration = from.duration

    internal fun build(): BoxZoomGestureOptions {
      requireNonnegativeFinite(duration, "duration")
      return BoxZoomGestureOptions(enabled, duration)
    }
  }
}
