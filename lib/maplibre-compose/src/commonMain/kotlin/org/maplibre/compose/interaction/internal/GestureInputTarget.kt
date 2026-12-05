package org.maplibre.compose.interaction.internal

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import org.maplibre.compose.camera.internal.CameraInputToken
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.GestureResult
import org.maplibre.nativeffi.ScreenPoint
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

  /** Accepted input invalidates older asynchronous camera fallthrough, such as a tap's zoom. */
  fun observeInput(): Long

  val inputGeneration: Long

  /**
   * Takes the camera for new input: programmatic camera commands in flight end, and a later one
   * calls [onGestureCancelled]. Returns a token that never accepts commands while the map can't
   * take gestures.
   */
  fun acquireGesture(): CameraInputToken

  /** Called when a camera command or newer input takes the camera from the current gesture. */
  var onGestureCancelled: (() -> Unit)?

  /** The map's size, in logical pixels. */
  val viewportSize: DpSize

  /**
   * The time, in milliseconds, of a sample [ageMillis] older than now, on the recognizer's clock,
   * which only goes forward: a sample older than the last one counts as the same time.
   */
  fun gestureTime(ageMillis: Double = 0.0): Double

  /** The recognizer's clock now, without moving it forward. */
  fun gestureNow(): Double

  /**
   * Sets the slops of the Compose input node that feeds the recognizer, or null without one. The
   * map's camera settings set the rest of the recognizer's options.
   */
  fun setGestureSlops(slops: GestureSlops?)

  /** The recognizer's result for [input], or null while the map has none. */
  fun handleGesture(input: GestureInput, timeMs: Double): GestureResult?

  /** The recognizer's result for a tick at [timeMs], or null while the map has none. */
  fun tickGestures(timeMs: Double): GestureResult?
}

/** The middle of the map, around which input without a position zooms and turns. */
internal fun GestureInputTarget.viewportCenter(): ScreenPoint =
  ScreenPoint(viewportSize.width.value / 2.0, viewportSize.height.value / 2.0)
