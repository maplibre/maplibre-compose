package org.maplibre.compose.camera.internal

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import kotlin.time.Duration
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.interaction.internal.GestureMomentum
import org.maplibre.spatialk.geojson.Position

/**
 * What camera input needs from a presented map, whichever recognizer turns its input into camera
 * movement. Screen distances are dp.
 */
internal interface GestureInputTarget {
  val isGestureReady: Boolean

  /** Revokes accepted commands and submits backend cancellation. */
  fun cancelGesture(token: CameraInputToken)

  fun positionFromScreenLocation(offset: DpOffset): Position?
}

/**
 * Camera operations for the input recognizers that compose runs itself, as in the browser. Screen
 * distances are dp.
 */
internal interface CameraInputTarget : GestureInputTarget {
  /** Accepted input invalidates older asynchronous camera fallthrough, even before recognition. */
  fun observeInput(): Long

  val inputGeneration: Long

  fun onGestureStartedIfCurrent(generation: Long): CameraInputToken?

  fun boxZoomFit(rect: DpRect): BoxZoomFit? =
    boxZoomFit(rect, getCameraPosition(), ::positionFromScreenLocation)

  suspend fun fitBoundsAwaitingTransition(
    fit: BoxZoomFit,
    duration: Duration,
    gestureToken: CameraInputToken,
  )

  /** Accepted presses revoke camera work before the drag crosses slop. */
  fun interruptCamera()

  fun getCameraPosition(): CameraPosition

  /** The token identifies this gesture's camera calls, so one ending late cannot close a newer. */
  fun onGestureStarted(): CameraInputToken

  /**
   * Whether the engine continues a gesture with [onGestureEnded]'s momentum. Otherwise the input
   * layer runs the momentum frame by frame before it ends the gesture.
   */
  val runsMomentum: Boolean
    get() = false

  /**
   * Ends [token]'s input. A target that [runsMomentum] continues the gesture with [momentum] and
   * completes [token] when the momentum ends or something stops it.
   */
  fun onGestureEnded(token: CameraInputToken, momentum: GestureMomentum? = null)

  /** Jumps the camera. */
  fun moveBy(deltaX: Double, deltaY: Double, gestureToken: CameraInputToken? = null)

  fun scaleBy(scale: Double, anchor: DpOffset?, gestureToken: CameraInputToken? = null)

  fun rotateAndPitchBy(
    bearingDelta: Double,
    pitchDelta: Double,
    anchor: DpOffset? = null,
    gestureToken: CameraInputToken? = null,
    feedback: Boolean = false,
  )

  /** Suspends until the map hands the camera back at the end of the transition. */
  suspend fun moveByAwaitingTransition(
    deltaX: Double,
    deltaY: Double,
    duration: Duration,
    gestureToken: CameraInputToken,
  )

  suspend fun scaleByAwaitingTransition(
    scale: Double,
    anchor: DpOffset?,
    duration: Duration,
    gestureToken: CameraInputToken,
  )

  suspend fun rotateAndPitchByAwaitingTransition(
    bearingDelta: Double,
    pitchDelta: Double,
    duration: Duration,
    gestureToken: CameraInputToken,
    anchor: DpOffset? = null,
  )
}
