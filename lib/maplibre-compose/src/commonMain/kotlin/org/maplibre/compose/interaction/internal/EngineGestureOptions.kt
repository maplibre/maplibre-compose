package org.maplibre.compose.interaction.internal

import org.maplibre.compose.interaction.AxisGestureOptions
import org.maplibre.compose.interaction.GestureAnchor
import org.maplibre.compose.interaction.GestureMomentum
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MomentumDecay
import org.maplibre.compose.interaction.UnspecifiedGestureAnchor
import org.maplibre.compose.interaction.UnspecifiedMomentumDecay
import org.maplibre.compose.map.internal.toFfi
import org.maplibre.compose.map.internal.toFfiElasticity
import org.maplibre.nativeffi.AxisDetent
import org.maplibre.nativeffi.AxisMomentum
import org.maplibre.nativeffi.AxisMomentumData
import org.maplibre.nativeffi.AxisNotch
import org.maplibre.nativeffi.AxisNotches
import org.maplibre.nativeffi.CameraDetents
import org.maplibre.nativeffi.CameraElasticity
import org.maplibre.nativeffi.CameraMomentum
import org.maplibre.nativeffi.CameraNotches
import org.maplibre.nativeffi.GestureAnchor as FfiGestureAnchor
import org.maplibre.nativeffi.GestureAxes
import org.maplibre.nativeffi.GestureBehaviorOptions
import org.maplibre.nativeffi.GestureBoxZoomOptions
import org.maplibre.nativeffi.GestureDragOptions
import org.maplibre.nativeffi.GestureMetrics
import org.maplibre.nativeffi.GestureOptions as FfiGestureOptions
import org.maplibre.nativeffi.GesturePinchOptions
import org.maplibre.nativeffi.GestureTapDragOptions
import org.maplibre.nativeffi.GestureTapZoomOptions
import org.maplibre.nativeffi.GlobePanMode as FfiGlobePanMode
import org.maplibre.nativeffi.MomentumCurve
import org.maplibre.nativeffi.MomentumFriction
import org.maplibre.nativeffi.UnitBezier

/**
 * The recognizer options for these [GestureOptions], with Compose's [slops] when a Compose input
 * node feeds the recognizer. Unset metrics and delta timing otherwise use the recognizer's
 * defaults. How the camera glides, settles, and reports notches is the map's; see
 * [cameraFeelOptions].
 */
internal fun GestureOptions.toFfi(slops: GestureSlops?): FfiGestureOptions =
  FfiGestureOptions(
    axes =
      GestureAxes(
        pan = pan.enabled,
        zoom = zoom.enabled,
        bearing = rotate.enabled,
        pitch = pitch.enabled,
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

/**
 * The map options for how the camera moves under gestures. Each field is null when it is the same
 * as in the options of [previous]; without [previous], every field is set.
 */
internal class CameraFeelOptions(
  val globePanMode: FfiGlobePanMode?,
  val elasticity: CameraElasticity?,
  val detents: CameraDetents?,
  val notches: CameraNotches?,
  val momentum: CameraMomentum?,
) {
  val isEmpty: Boolean
    get() =
      globePanMode == null &&
        elasticity == null &&
        detents == null &&
        notches == null &&
        momentum == null
}

internal fun GestureOptions.cameraFeelOptions(previous: GestureOptions? = null): CameraFeelOptions {
  fun changed(part: GestureOptions.() -> Any?) = previous == null || part() != previous.part()
  return CameraFeelOptions(
    globePanMode = if (changed { pan.globeMode }) pan.globeMode.toFfi() else null,
    elasticity =
      if (changed { listOf(pan.elasticity, zoom.elasticity, rotate.elasticity, pitch.elasticity) })
        toFfiElasticity()
      else null,
    detents =
      if (changed { listOf(zoom.detentParts, rotate.detentParts, pitch.detentParts) })
        CameraDetents(
          zoom = zoom.toFfiDetent(),
          bearing = rotate.toFfiDetent(),
          pitch = pitch.toFfiDetent(),
        )
      else null,
    notches =
      if (changed { listOf(zoom.notchGrid, rotate.notchGrid, pitch.notchGrid) })
        CameraNotches(
          zoom = zoom.toFfiNotches(),
          bearing = rotate.toFfiNotches(),
          pitch = pitch.toFfiNotches(),
        )
      else null,
    momentum =
      if (changed { listOf(pan.momentum, zoom.momentum, rotate.momentum, pitch.momentum) })
        CameraMomentum(
          pan = pan.momentum.toFfi(),
          zoom = zoom.momentum.toFfi(),
          bearing = rotate.momentum.toFfi(),
          pitch = pitch.momentum.toFfi(),
        )
      else null,
  )
}

private val AxisGestureOptions.detentParts: Any
  get() = detent to snapping

/** The notches' grids; a notch's index in the list is its kind. */
private val AxisGestureOptions.notchGrid: List<Pair<Double, Double>>
  get() = haptics.map { it.spacing to it.offset }

/** Zero width and strength turn resistance off, and zero tolerance turns snapping off. */
private fun AxisGestureOptions.toFfiDetent(): AxisDetent =
  AxisDetent(
    spacing = detent.spacing,
    offset = detent.offset,
    width = if (detent.enabled) detent.width else 0.0,
    strength = if (detent.enabled) detent.strength else 0.0,
    snapTolerance = if (snapping.enabled) snapping.tolerance else 0.0,
    snapDurationMs = snapping.duration.inWholeMicroseconds / 1000.0,
  )

private fun AxisGestureOptions.toFfiNotches(): AxisNotches =
  AxisNotches(
    haptics.mapIndexed { kind, notch -> AxisNotch(notch.spacing, notch.offset, kind.toUInt()) },
  )

private fun GestureAnchor.toFfi(): FfiGestureAnchor =
  when (this) {
    GestureAnchor.FocalPoint -> FfiGestureAnchor.FOCAL_POINT
    GestureAnchor.CameraCenter -> FfiGestureAnchor.CAMERA_CENTER
    UnspecifiedGestureAnchor -> error("UnspecifiedGestureAnchor is not valid")
  }

/** Infinite limits are the engine's own "none". */
private fun GestureMomentum.toFfi(): AxisMomentum {
  if (!enabled) return AxisMomentum(data = AxisMomentumData.None)
  return when (val decay = decay) {
    is MomentumDecay.Friction ->
      AxisMomentum(
        data =
          AxisMomentumData.Friction(
            MomentumFriction(
              halfLifeMs = decay.halfLife.inWholeMicroseconds / 1000.0,
              stopSpeed = decay.stopSpeed,
            ),
          ),
        minSpeed = decay.minSpeed,
        maxSpeed = decay.maxSpeed,
        maxDistance = decay.maxDistance,
      )
    is MomentumDecay.Curve ->
      AxisMomentum(
        data =
          AxisMomentumData.Curve(
            MomentumCurve(
              referenceSpeed = decay.referenceSpeed,
              durationMs = decay.duration.inWholeMicroseconds / 1000.0,
              durationExponent = decay.durationExponent,
              easing =
                UnitBezier(decay.easing.x1, decay.easing.y1, decay.easing.x2, decay.easing.y2),
            ),
          ),
        minSpeed = decay.minSpeed,
        maxSpeed = decay.maxSpeed,
        maxDistance = decay.maxDistance,
      )
    UnspecifiedMomentumDecay -> error("UnspecifiedMomentumDecay is not valid")
  }
}
