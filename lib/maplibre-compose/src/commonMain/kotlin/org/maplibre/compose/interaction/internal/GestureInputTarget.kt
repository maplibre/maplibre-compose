package org.maplibre.compose.interaction.internal

import androidx.compose.ui.unit.DpOffset
import org.maplibre.compose.camera.internal.CameraInputToken
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.GestureResult
import org.maplibre.nativeffi.RuntimeEventCameraNotch
import org.maplibre.spatialk.geojson.Position

/**
 * A presented map, whose gesture recognizer turns the input that Compose translates into camera
 * movement. Screen distances are dp. Main thread only.
 */
internal interface GestureInputTarget {
  val isGestureReady: Boolean

  /** Revokes accepted commands and submits backend cancellation. */
  fun cancelGesture(token: CameraInputToken)

  fun positionFromScreenLocation(offset: DpOffset): Position?

  /**
   * Takes the camera for new input: programmatic camera commands in flight end, and a later one
   * calls [onGestureCancelled]. Returns a token that never accepts commands while the map can't
   * take gestures.
   */
  fun acquireGesture(): CameraInputToken

  /**
   * Called when a camera animation, a stop, an option that turns the gesture off, or newer input
   * takes the camera from the current gesture.
   */
  var onGestureCancelled: (() -> Unit)?

  /** Called when a gesture or its glide reaches a notch of the map's camera. */
  var onCameraNotch: ((RuntimeEventCameraNotch) -> Unit)?

  /**
   * The time now, in milliseconds, on the recognizer's clock, which only goes forward: it is never
   * earlier than a time already given to the recognizer.
   */
  fun gestureTime(): Double

  /** The recognizer's clock now, without moving it forward. */
  fun gestureNow(): Double

  /**
   * Sets the slops of the Compose input node that feeds the recognizer, or null without one. The
   * map's camera settings set the rest of the recognizer's options.
   */
  fun setGestureSlops(slops: GestureSlops?)

  /** The recognizer's result for [input], or null while the map has none. */
  fun handleGesture(input: GestureInput, timeMs: Double): GestureResult?
}
