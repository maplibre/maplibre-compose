package org.maplibre.compose.interaction.internal

import org.maplibre.compose.interaction.MomentumPlanner
import org.maplibre.nativeffi.GestureAxisOptions
import org.maplibre.nativeffi.GestureNotch
import org.maplibre.nativeffi.GestureOptions
import org.maplibre.nativeffi.GesturePanOptions
import org.maplibre.nativeffi.MomentumDecay as FfiMomentumDecay
import org.maplibre.nativeffi.MomentumDecayModel
import org.maplibre.nativeffi.MomentumSnap

/**
 * The recognizer options for these camera settings. Taps leave their zoom to compose, which zooms
 * only when no click handler consumed the tap.
 */
internal fun CameraSettings.toGestureOptions(): GestureOptions =
  GestureOptions(
    doubleTapZoom = 0.0,
    twoFingerTapZoom = 0.0,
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
  )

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
    // The recognizer's curve starts from Android's fling, which is the only planner it has.
    is MomentumDecay.Ease -> {
      check(planner == MomentumPlanner.AndroidFling) {
        "MapLibre Native glides only along MomentumPlanner.AndroidFling, not $planner"
      }
      FfiMomentumDecay(
        model = MomentumDecayModel.CURVE,
        minSpeed = minSpeed,
        maxDistance = maxDistance,
      )
    }
  }
