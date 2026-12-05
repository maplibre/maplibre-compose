package org.maplibre.compose.camera.internal

import androidx.compose.ui.unit.DpOffset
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
