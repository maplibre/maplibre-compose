package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import org.maplibre.compose.interaction.internal.MomentumDefaults
import org.maplibre.compose.interaction.internal.PlatformPanDecay

/**
 * Which camera movements the user's gestures may make, how each gesture behaves, and how camera
 * axes glide, settle, and give haptic feedback.
 *
 * MapLibre recognizes the gestures, so each gesture behaves the same on every map. A gesture in
 * progress keeps the options it started with, and changes apply from the next gesture. A change
 * that turns off a gesture or camera axis also cancels the gesture in progress.
 *
 * @property pan Pan permission, release momentum, limit elasticity, and globe panning mode.
 * @property zoom Zoom permission, release momentum, detents, limit elasticity, and haptic notches.
 * @property rotate Bearing permission, release momentum, detents, limit elasticity, and haptic
 *   notches.
 * @property pitch Pitch permission, release momentum, detents, limit elasticity, and haptic
 *   notches.
 * @property drag Single-pointer pan and rotate/pitch drag behavior.
 * @property pinch Two-pointer pinch, twist, and tilt behavior and thresholds.
 * @property quickZoom Double-tap drag (quick zoom) behavior.
 * @property doubleTap Double-tap / double-click zoom behavior.
 * @property twoFingerTap Two-finger tap zoom behavior.
 * @property scroll Mouse wheel zoom behavior.
 * @property boxZoom Shift+drag box-zoom behavior.
 */
@Immutable
public data class GestureOptions
private constructor(
  public val pan: PanGestureOptions,
  public val zoom: AxisGestureOptions,
  public val rotate: AxisGestureOptions,
  public val pitch: AxisGestureOptions,
  public val drag: DragGestureOptions,
  public val pinch: PinchGestureOptions,
  public val quickZoom: QuickZoomGestureOptions,
  public val doubleTap: TapZoomGestureOptions,
  public val twoFingerTap: TapZoomGestureOptions,
  public val scroll: ScrollGestureOptions,
  public val boxZoom: BoxZoomGestureOptions,
) {
  /** Edits [from]; omitted settings inherit. */
  public constructor(
    from: GestureOptions = Standard,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  private constructor(
    builder: Builder,
  ) : this(
    pan = builder.panBuilder.build(),
    zoom = builder.zoomBuilder.build(),
    rotate = builder.rotateBuilder.build(),
    pitch = builder.pitchBuilder.build(),
    drag = builder.dragBuilder.build(),
    pinch = builder.pinchBuilder.build(),
    quickZoom = builder.quickZoomBuilder.build(),
    doubleTap = builder.doubleTapBuilder.build(),
    twoFingerTap = builder.twoFingerTapBuilder.build(),
    scroll = builder.scrollBuilder.build(),
    boxZoom = builder.boxZoomBuilder.build(),
  )

  /** Mutable builder for [GestureOptions]. */
  @MapInteractionDsl
  public class Builder internal constructor(from: GestureOptions) {
    internal val panBuilder = PanGestureOptions.Builder(from.pan)
    internal val zoomBuilder = AxisGestureOptions.Builder(from.zoom, MomentumDefaults.ZoomFriction)
    internal val rotateBuilder =
      AxisGestureOptions.Builder(from.rotate, MomentumDefaults.BearingFriction)
    internal val pitchBuilder =
      AxisGestureOptions.Builder(from.pitch, MomentumDefaults.PitchFriction)
    internal val dragBuilder = DragGestureOptions.Builder(from.drag)
    internal val pinchBuilder = PinchGestureOptions.Builder(from.pinch)
    internal val quickZoomBuilder = QuickZoomGestureOptions.Builder(from.quickZoom)
    internal val doubleTapBuilder = TapZoomGestureOptions.Builder(from.doubleTap)
    internal val twoFingerTapBuilder = TapZoomGestureOptions.Builder(from.twoFingerTap)
    internal val scrollBuilder = ScrollGestureOptions.Builder(from.scroll)
    internal val boxZoomBuilder = BoxZoomGestureOptions.Builder(from.boxZoom)

    /**
     * Configures pan permission and release momentum. Release momentum applies to drags,
     * two-pointer pans, and [org.maplibre.compose.map.MapState.fling]. Scroll and platform pan
     * input use the inertia that the host supplies.
     */
    public fun pan(block: PanGestureOptions.Builder.() -> Unit) {
      panBuilder.apply(block)
    }

    /**
     * Configures zoom permission, release momentum, detents, and haptic notches. Release momentum
     * applies to touch pinches, quick zoom, and platform scale gestures. Scroll input uses the
     * inertia that the host supplies.
     *
     * By default, zoom slows by friction with a half-life of 140 ms, stops at 0.01 levels per
     * second, and moves at most 2.5 levels. The detent's targets are whole levels. Its resistance
     * is off by default; a block starts from a ±0.15 level well at 0.5 strength. Its snap is off by
     * default; a block starts from within half a level, over 300 ms.
     */
    public fun zoom(block: AxisGestureOptions.Builder.() -> Unit) {
      zoomBuilder.apply(block)
    }

    /**
     * Configures bearing permission, release momentum, detents, and haptic notches. Release
     * momentum applies to recognized two-pointer rotation; single-pointer rotate/pitch drags and
     * keys add no rotation momentum.
     *
     * By default, rotation slows by friction with a half-life of 140 ms, stops at 1 degree per
     * second, and needs a release of at least 60. The detent's target is north, with resistance
     * (±12° at 0.5 strength) and snap (within 7° over 300 ms) on by default, and haptics tick at
     * north with [HapticFeedbackType.SegmentTick].
     */
    public fun rotate(block: AxisGestureOptions.Builder.() -> Unit) {
      rotateBuilder.apply(block)
    }

    /**
     * Configures pitch permission, release momentum, detents, and haptic notches. Release momentum
     * applies to pointer pitch drags and two-finger tilts.
     *
     * By default, pitch slows by friction with a half-life of 140 ms, stops at 1 degree per second,
     * and needs a release of at least 5. The detent's targets are flat and every 90° from it. Its
     * resistance is off by default; a block starts from a ±10° well at 0.5 strength. Its snap is
     * off by default; a block starts from within 7°, over 300 ms.
     */
    public fun pitch(block: AxisGestureOptions.Builder.() -> Unit) {
      pitchBuilder.apply(block)
    }

    /** Configures single-pointer pan and rotate/pitch drag behavior. */
    public fun drag(block: DragGestureOptions.Builder.() -> Unit) {
      dragBuilder.apply(block)
    }

    /** Configures two-pointer pinch, twist, and tilt behavior and thresholds. */
    public fun pinch(block: PinchGestureOptions.Builder.() -> Unit) {
      pinchBuilder.apply(block)
    }

    /** Configures double-tap drag (quick zoom) behavior. */
    public fun quickZoom(block: QuickZoomGestureOptions.Builder.() -> Unit) {
      quickZoomBuilder.apply(block)
    }

    /** Configures double-tap and double-click zoom behavior. */
    public fun doubleTap(block: TapZoomGestureOptions.Builder.() -> Unit) {
      doubleTapBuilder.apply(block)
    }

    /** Configures two-finger tap zoom behavior. */
    public fun twoFingerTap(block: TapZoomGestureOptions.Builder.() -> Unit) {
      twoFingerTapBuilder.apply(block)
    }

    /** Configures mouse wheel zoom behavior. */
    public fun scroll(block: ScrollGestureOptions.Builder.() -> Unit) {
      scrollBuilder.apply(block)
    }

    /** Configures Shift+drag box-zoom behavior. */
    public fun boxZoom(block: BoxZoomGestureOptions.Builder.() -> Unit) {
      boxZoomBuilder.apply(block)
    }
  }

  public companion object {
    /** Every camera movement and standard gesture enabled with engine defaults. */
    public val Standard: GestureOptions =
      GestureOptions(
        pan =
          PanGestureOptions(
            enabled = true,
            momentum = GestureMomentum(enabled = true, decay = PlatformPanDecay),
            elasticity = MomentumDefaults.PanElasticity,
            globeMode = GlobePanMode.Turntable,
          ),
        zoom =
          AxisGestureOptions(
            enabled = true,
            momentum = GestureMomentum(enabled = true, decay = MomentumDefaults.ZoomFriction),
            haptics = emptyList(),
            detent = MomentumDefaults.ZoomDetent,
            elasticity = MomentumDefaults.ZoomElasticity,
          ),
        rotate =
          AxisGestureOptions(
            enabled = true,
            momentum = GestureMomentum(enabled = true, decay = MomentumDefaults.BearingFriction),
            haptics = listOf(HapticNotch(360.0, 0.0, HapticFeedbackType.SegmentTick)),
            detent = MomentumDefaults.BearingDetent,
            elasticity = MomentumDefaults.BearingElasticity,
          ),
        pitch =
          AxisGestureOptions(
            enabled = true,
            momentum = GestureMomentum(enabled = true, decay = MomentumDefaults.PitchFriction),
            haptics = emptyList(),
            detent = MomentumDefaults.PitchDetent,
            elasticity = MomentumDefaults.PitchElasticity,
          ),
        drag = DragGestureOptions(),
        pinch = PinchGestureOptions(),
        quickZoom = QuickZoomGestureOptions(),
        doubleTap = TapZoomGestureOptions(enabled = true, zoomLevels = 1.0),
        twoFingerTap = TapZoomGestureOptions(enabled = true, zoomLevels = -1.0),
        scroll = ScrollGestureOptions(),
        boxZoom = BoxZoomGestureOptions(),
      )

    /** No camera movement allowed from gestures. */
    public val None: GestureOptions =
      GestureOptions(Standard) {
        pan { enabled = false }
        zoom { enabled = false }
        rotate { enabled = false }
        pitch { enabled = false }
      }
  }
}
