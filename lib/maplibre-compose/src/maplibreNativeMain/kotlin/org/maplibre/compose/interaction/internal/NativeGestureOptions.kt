package org.maplibre.compose.interaction.internal

import org.maplibre.compose.interaction.GestureAnchor
import org.maplibre.compose.interaction.QuickZoomDirection
import org.maplibre.nativeffi.GestureAnchor as FfiGestureAnchor
import org.maplibre.nativeffi.GestureAxes
import org.maplibre.nativeffi.GestureAxisOptions
import org.maplibre.nativeffi.GestureBehaviorOptions
import org.maplibre.nativeffi.GestureMetrics
import org.maplibre.nativeffi.GestureNotch
import org.maplibre.nativeffi.GestureOptions
import org.maplibre.nativeffi.GesturePanOptions
import org.maplibre.nativeffi.GestureTapDragOptions
import org.maplibre.nativeffi.GestureTapZoomOptions
import org.maplibre.nativeffi.MomentumDecay as FfiMomentumDecay
import org.maplibre.nativeffi.MomentumDecayModel
import org.maplibre.nativeffi.MomentumSnap
import org.maplibre.nativeffi.UnitBezier

/**
 * The recognizer options for these camera settings and [tapDrag]. Taps leave their zoom to compose,
 * which zooms only when no click handler consumed the tap.
 */
internal fun CameraSettings.toGestureOptions(
  tapDrag: TapDragBinding,
  slops: GestureSlops? = null,
): GestureOptions =
  GestureOptions(
    axes =
      GestureAxes(
        pan =
          GesturePanOptions(
            enabled = pan.enabled,
            glides = pan.momentum.enabled,
            momentum = pan.momentum.decay.toFfi(),
          ),
        zoom = axis(zoom.enabled, zoom.momentum, zoom.snapping, emptyList()),
        bearing =
          axis(
            rotate.enabled,
            rotate.momentum,
            rotate.snapping,
            rotate.haptics.mapIndexed { kind, notch ->
              GestureNotch(notch.spacing, notch.offset, kind.toUInt())
            },
          ),
        pitch = axis(pitch.enabled, pitch.momentum, pitch.snapping, emptyList()),
      ),
    gestures =
      GestureBehaviorOptions(
        tapDrag =
          GestureTapDragOptions(
            enabled = tapDrag.enabled,
            zoomPerPx =
              if (tapDrag.direction == QuickZoomDirection.DownZoomsIn) TapDragZoomPerDp
              else -TapDragZoomPerDp,
            anchor =
              when (tapDrag.anchor) {
                GestureAnchor.Input -> FfiGestureAnchor.FOCAL_POINT
                GestureAnchor.CameraCenter -> FfiGestureAnchor.CAMERA_CENTER
              },
          ),
        doubleTap = GestureTapZoomOptions(enabled = false),
        twoFingerTap = GestureTapZoomOptions(enabled = false),
      ),
    metrics =
      GestureMetrics(
        touchSlop = slops?.touch,
        pointerSlop = slops?.let { it.touch * MouseToTouchSlopRatio },
      ),
  )

/**
 * Compose's slops in logical pixels. The recognizer's touch and pen gestures wait for [touch], as a
 * Compose drag or transform does, and its mouse drags for the mouse slop that Compose derives from
 * it.
 */
internal data class GestureSlops(val touch: Double)

/** The ratio of Compose's mouse slop to its touch slop. */
private const val MouseToTouchSlopRatio = 0.125

/** The recognizer's own rate: a zoom level every 128 dp. */
private const val TapDragZoomPerDp = 1.0 / 128.0

private fun axis(
  enabled: Boolean,
  momentum: Momentum,
  snapping: Snapping,
  notches: List<GestureNotch>,
): GestureAxisOptions =
  GestureAxisOptions(
    enabled = enabled,
    glides = momentum.enabled,
    momentum = momentum.decay.toFfi(),
    snaps = snapping.enabled,
    snap =
      MomentumSnap(
        spacing = snapping.spacing,
        offset = snapping.offset,
        tolerance = snapping.tolerance,
        durationMs = snapping.duration.inWholeMicroseconds / 1000.0,
      ),
    notches = notches,
  )

/** Infinite limits are the recognizer's own "none". */
private fun MomentumDecay.toFfi(): FfiMomentumDecay =
  when (this) {
    is MomentumDecay.Friction ->
      FfiMomentumDecay(
        model = MomentumDecayModel.FRICTION,
        halfLifeMs = halfLife.inWholeMicroseconds / 1000.0,
        stopSpeed = stopSpeed,
        minSpeed = minSpeed,
        maxSpeed = maxSpeed,
        maxDistance = maxDistance,
      )
    is MomentumDecay.Curve ->
      FfiMomentumDecay(
        model = MomentumDecayModel.CURVE,
        referenceSpeed = referenceSpeed,
        durationMs = duration.inWholeMicroseconds / 1000.0,
        durationExponent = durationExponent,
        easing = UnitBezier(easing.x1, easing.y1, easing.x2, easing.y2),
        minSpeed = minSpeed,
        maxSpeed = maxSpeed,
        maxDistance = maxDistance,
      )
  }
