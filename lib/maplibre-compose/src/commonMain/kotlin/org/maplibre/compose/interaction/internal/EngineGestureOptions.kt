package org.maplibre.compose.interaction.internal

import org.maplibre.compose.interaction.AxisGestureOptions
import org.maplibre.compose.interaction.GestureAnchor
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MomentumDecay
import org.maplibre.compose.interaction.UnspecifiedGestureAnchor
import org.maplibre.compose.interaction.UnspecifiedMomentumDecay
import org.maplibre.nativeffi.GestureAnchor as FfiGestureAnchor
import org.maplibre.nativeffi.GestureAxes
import org.maplibre.nativeffi.GestureAxisOptions
import org.maplibre.nativeffi.GestureBehaviorOptions
import org.maplibre.nativeffi.GestureBoxZoomOptions
import org.maplibre.nativeffi.GestureDetent as FfiGestureDetent
import org.maplibre.nativeffi.GestureDragOptions
import org.maplibre.nativeffi.GestureMetrics
import org.maplibre.nativeffi.GestureNotch
import org.maplibre.nativeffi.GestureOptions as FfiGestureOptions
import org.maplibre.nativeffi.GesturePanOptions
import org.maplibre.nativeffi.GesturePinchOptions
import org.maplibre.nativeffi.GestureTapDragOptions
import org.maplibre.nativeffi.GestureTapZoomOptions
import org.maplibre.nativeffi.MomentumDecay as FfiMomentumDecay
import org.maplibre.nativeffi.MomentumDecayModel
import org.maplibre.nativeffi.MomentumSnap
import org.maplibre.nativeffi.UnitBezier

/**
 * The recognizer options for these [GestureOptions], with Compose's [slops] when a Compose input
 * node feeds the recognizer. Unset metrics and delta timing otherwise use the recognizer's
 * defaults.
 */
internal fun GestureOptions.toFfi(slops: GestureSlops?): FfiGestureOptions =
  FfiGestureOptions(
    axes =
      GestureAxes(
        pan =
          GesturePanOptions(
            enabled = pan.enabled,
            glides = pan.momentum.enabled,
            momentum = pan.momentum.decay.toFfi(),
          ),
        zoom = zoom.toFfi(),
        bearing = rotate.toFfi(),
        pitch = pitch.toFfi(),
      ),
    gestures =
      GestureBehaviorOptions(
        drag =
          GestureDragOptions(
            pan = drag.panEnabled,
            rotateBearingPerPx = drag.rotateDegreesPerDp,
            rotatePitchPerPx = drag.pitchDegreesPerDp,
            rotateAnchor = drag.rotateAnchor.toFfi(),
          ),
        pinch =
          GesturePinchOptions(
            pan = pinch.panEnabled,
            zoom = pinch.zoomEnabled,
            rotate = pinch.rotateEnabled,
            pitch = pinch.pitchEnabled,
            rotateDuringZoom = pinch.rotateDuringZoom,
            zoomAnchor = pinch.zoomAnchor.toFfi(),
            rotateAnchor = pinch.rotateAnchor.toFfi(),
            pitchPerPx = pinch.pitchDegreesPerDp,
          ),
        tapDrag =
          GestureTapDragOptions(
            enabled = quickZoom.enabled,
            zoomPerPx = quickZoom.zoomLevelsPerDp,
            anchor = quickZoom.anchor.toFfi(),
          ),
        doubleTap =
          GestureTapZoomOptions(
            enabled = doubleTap.enabled,
            zoomLevels = doubleTap.zoomLevels,
            anchor = doubleTap.anchor.toFfi(),
          ),
        twoFingerTap =
          GestureTapZoomOptions(
            enabled = twoFingerTap.enabled,
            zoomLevels = twoFingerTap.zoomLevels,
            anchor = twoFingerTap.anchor.toFfi(),
          ),
        boxZoom =
          GestureBoxZoomOptions(
            enabled = boxZoom.enabled,
            durationMs = boxZoom.duration.inWholeMicroseconds / 1000.0,
          ),
      ),
    metrics =
      GestureMetrics(
        touchSlop = slops?.touch,
        pointerSlop = slops?.let { it.touch * MouseToTouchSlopRatio },
        pinchZoomThreshold = pinch.zoomThreshold,
        pinchRotateThreshold = pinch.rotateThreshold.value.toDouble(),
        pinchPitchSlop = pinch.pitchStartSlop.value.toDouble(),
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

private fun AxisGestureOptions.toFfi(): GestureAxisOptions =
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
    notches =
      haptics.mapIndexed { kind, notch ->
        GestureNotch(notch.spacing, notch.offset, kind.toUInt())
      },
    detents = detent.enabled,
    detent =
      FfiGestureDetent(
        spacing = detent.spacing,
        offset = detent.offset,
        width = detent.width,
        strength = detent.strength,
      ),
  )

private fun GestureAnchor.toFfi(): FfiGestureAnchor =
  when (this) {
    GestureAnchor.FocalPoint -> FfiGestureAnchor.FOCAL_POINT
    GestureAnchor.CameraCenter -> FfiGestureAnchor.CAMERA_CENTER
    UnspecifiedGestureAnchor -> error("UnspecifiedGestureAnchor is not valid")
  }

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
    UnspecifiedMomentumDecay -> error("UnspecifiedMomentumDecay is not valid")
  }
