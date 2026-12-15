package org.maplibre.compose.interaction.internal

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.interaction.GestureAnchor
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.HapticNotchTrigger
import org.maplibre.nativeffi.AxisDetent
import org.maplibre.nativeffi.AxisMomentumData
import org.maplibre.nativeffi.AxisNotch
import org.maplibre.nativeffi.GestureAnchor as FfiGestureAnchor

class GestureOptionsTest {
  @Test
  fun gesture_options_map_all_behaviors_metrics_and_haptics_to_ffi() {
    val options = GestureOptions {
      zoom { haptics { notch(spacing = 1.0, offset = 0.0, type = HapticFeedbackType.SegmentTick) } }
      pitch {
        momentum { enabled = false }
        haptics { notch(spacing = 30.0, offset = 0.0, type = HapticFeedbackType.LongPress) }
      }
      drag {
        panEnabled = false
        rotateDegreesPerDp = 0.25
        pitchDegreesPerDp = 0.75
        rotateAnchor = GestureAnchor.FocalPoint
      }
      pinch {
        panEnabled = false
        zoomEnabled = true
        rotateEnabled = false
        pitchEnabled = true
        rotateDuringZoom = false
        zoomAnchor = GestureAnchor.CameraCenter
        rotateAnchor = GestureAnchor.CameraCenter
        pitchDegreesPerDp = 0.5
        zoomThreshold = 0.2
        rotateThreshold = 30.dp
        pitchStartSlop = 8.dp
      }
      quickZoom {
        enabled = false
        zoomLevelsPerDp = -0.01
        anchor = GestureAnchor.FocalPoint
      }
      doubleTap {
        enabled = false
        zoomLevels = 2.0
        anchor = GestureAnchor.CameraCenter
      }
      twoFingerTap {
        enabled = false
        zoomLevels = -2.0
        anchor = GestureAnchor.CameraCenter
      }
      boxZoom {
        enabled = false
        duration = 250.milliseconds
      }
    }

    val ffi = options.toFfi(GestureSlops(touch = 12.0))
    val feel = options.cameraFeelOptions()
    assertEquals(1, feel.notches?.zoom?.notches?.size)
    assertEquals(1, feel.notches?.bearing?.notches?.size)
    assertEquals(1, feel.notches?.pitch?.notches?.size)
    assertEquals(AxisMomentumData.None, feel.momentum?.pitch?.data)

    assertEquals(false, ffi.gestures.drag.pan)
    assertEquals(0.25, ffi.gestures.drag.rotateBearingPerPx)
    assertEquals(0.75, ffi.gestures.drag.rotatePitchPerPx)
    assertEquals(FfiGestureAnchor.FOCAL_POINT, ffi.gestures.drag.rotateAnchor)

    assertEquals(false, ffi.gestures.pinch.pan)
    assertEquals(true, ffi.gestures.pinch.zoom)
    assertEquals(false, ffi.gestures.pinch.rotate)
    assertEquals(true, ffi.gestures.pinch.pitch)
    assertEquals(false, ffi.gestures.pinch.rotateDuringZoom)
    assertEquals(FfiGestureAnchor.CAMERA_CENTER, ffi.gestures.pinch.zoomAnchor)
    assertEquals(FfiGestureAnchor.CAMERA_CENTER, ffi.gestures.pinch.rotateAnchor)
    assertEquals(0.5, ffi.gestures.pinch.pitchPerPx)

    assertEquals(false, ffi.gestures.tapDrag.enabled)
    assertEquals(-0.01, ffi.gestures.tapDrag.zoomPerPx)
    assertEquals(FfiGestureAnchor.FOCAL_POINT, ffi.gestures.tapDrag.anchor)

    assertEquals(false, ffi.gestures.doubleTap.enabled)
    assertEquals(2.0, ffi.gestures.doubleTap.zoomLevels)
    assertEquals(FfiGestureAnchor.CAMERA_CENTER, ffi.gestures.doubleTap.anchor)

    assertEquals(false, ffi.gestures.twoFingerTap.enabled)
    assertEquals(-2.0, ffi.gestures.twoFingerTap.zoomLevels)
    assertEquals(FfiGestureAnchor.CAMERA_CENTER, ffi.gestures.twoFingerTap.anchor)

    assertEquals(false, ffi.gestures.boxZoom.enabled)
    assertEquals(250.0, ffi.gestures.boxZoom.durationMs)

    assertEquals(12.0, ffi.metrics.touchSlop)
    assertEquals(1.5, ffi.metrics.pointerSlop)
    assertEquals(0.2, ffi.metrics.pinchZoomThreshold)
    assertEquals(30.0, ffi.metrics.pinchRotateThreshold)
    assertEquals(8.0, ffi.metrics.pinchPitchSlop)

    val withoutSlops = options.toFfi(null)
    assertNull(withoutSlops.metrics.touchSlop)
    assertNull(withoutSlops.metrics.pointerSlop)
    assertEquals(8.0, withoutSlops.metrics.pinchPitchSlop)
  }

  @Test
  fun gesture_options_inherit_omitted_fields() {
    val base = GestureOptions {
      pinch {
        zoomAnchor = GestureAnchor.CameraCenter
        pitchDegreesPerDp = 0.4
      }
      doubleTap { enabled = false }
    }
    val derived = GestureOptions(base) { pinch { pitchStartSlop = 6.dp } }
    assertEquals(GestureAnchor.CameraCenter, derived.pinch.zoomAnchor)
    assertEquals(0.4, derived.pinch.pitchDegreesPerDp)
    assertEquals(6.dp, derived.pinch.pitchStartSlop)
    assertFalse(derived.doubleTap.enabled)
    assertTrue(derived.twoFingerTap.enabled)
  }

  @Test
  fun invalid_gesture_behavior_options_are_rejected() {
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { drag { rotateDegreesPerDp = Double.NaN } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { drag { pitchDegreesPerDp = Double.POSITIVE_INFINITY } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { pinch { pitchDegreesPerDp = Double.NEGATIVE_INFINITY } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { pinch { zoomThreshold = -0.1 } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { pinch { rotateThreshold = (-1).dp } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { pinch { pitchStartSlop = Float.NaN.dp } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { quickZoom { zoomLevelsPerDp = Double.NaN } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { doubleTap { zoomLevels = Double.POSITIVE_INFINITY } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { twoFingerTap { zoomLevels = Double.NaN } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { boxZoom { duration = (-1).milliseconds } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { boxZoom { duration = Duration.INFINITE } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { zoom { detent { spacing = 0.0 } } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { zoom { detent { resistance { width = -1.0 } } } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { zoom { detent { resistance { strength = 1.5 } } } }
    }
  }

  @Test
  fun detents_and_haptic_triggers_map_to_ffi_and_preserve_defaults() {
    val standard = GestureOptions.Standard.cameraFeelOptions()
    assertEquals(0.0, standard.detents?.zoom?.width)
    assertEquals(0.0, standard.detents?.zoom?.snapTolerance)
    assertEquals(AxisDetent(360.0, 0.0, 12.0, 0.5, 7.0, 300.0), standard.detents?.bearing)
    assertEquals(0.0, standard.detents?.pitch?.width)
    assertEquals(listOf(AxisNotch(360.0, 0.0, 0u)), standard.notches?.bearing?.notches)
    assertEquals(HapticNotchTrigger.Active, GestureOptions.Standard.rotate.haptics.single().trigger)

    val custom = GestureOptions {
      zoom {
        detent {
          spacing = 2.0
          offset = 0.5
          resistance {
            width = 0.2
            strength = 0.75
          }
        }
      }
      rotate {
        detent { resistance { enabled = false } }
        haptics {
          notch(
            spacing = 90.0,
            type = HapticFeedbackType.SegmentTick,
            trigger = HapticNotchTrigger.ActiveAndMomentum,
          )
        }
      }
    }
    val ffi = custom.cameraFeelOptions()
    assertEquals(AxisDetent(2.0, 0.5, 0.2, 0.75, 0.0, 300.0), ffi.detents?.zoom)
    // Without resistance, rotation still snaps to north.
    assertEquals(AxisDetent(360.0, 0.0, 0.0, 0.0, 7.0, 300.0), ffi.detents?.bearing)

    // An update sends only the parts that changed.
    assertTrue(custom.cameraFeelOptions(custom).isEmpty)
    val changed = custom.cameraFeelOptions(GestureOptions.Standard)
    assertNotNull(changed.detents)
    assertNotNull(changed.notches)
    assertNull(changed.momentum)
    assertNull(changed.elasticity)
    assertNull(changed.globePanMode)
    assertEquals(HapticNotchTrigger.ActiveAndMomentum, custom.rotate.haptics.single().trigger)
  }
}
