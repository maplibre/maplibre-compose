package org.maplibre.compose.interaction

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.maplibre.compose.camera.internal.CameraInputToken
import org.maplibre.compose.interaction.internal.ClickPath
import org.maplibre.compose.interaction.internal.GestureInputTarget
import org.maplibre.compose.interaction.internal.GestureSlops
import org.maplibre.compose.interaction.internal.MapInputAttachment
import org.maplibre.compose.map.MapState
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.GestureNextTick
import org.maplibre.nativeffi.GestureResult
import org.maplibre.nativeffi.ScreenBox
import org.maplibre.nativeffi.RuntimeEventCameraNotch
import org.maplibre.spatialk.geojson.Position

/**
 * A gesture recognizer, installed as [state]'s map input, that records the input that compose
 * translates for it and answers with [result]. Every gesture it admits holds the camera until it
 * completes.
 */
internal class RecordingRecognizerTarget(private val state: MapState) : GestureInputTarget {
  val inputs = mutableListOf<GestureInput>()
  var slops: GestureSlops? = null
    private set

  var result: (GestureInput) -> GestureResult = { NoResult }

  var isInstantClick: suspend (ClickEvent) -> Boolean = { false }
  var instantDeliveries = 0
  var fallbackCaptures = 0

  init {
    state.inputAttachment =
      MapInputAttachment(
        target = this,
        captureClickPath = {
          fallbackCaptures++
          null
        },
        confirmInstantClick = { event ->
          if (isInstantClick(event)) {
            ClickPath({ true }) {
              instantDeliveries++
              ClickResult.Pass
            }
          } else {
            null
          }
        },
        gestureOptions = { GestureOptions.Standard },
        interactions = { MapInteractions.None },
        setEngaged = {},
      )
  }

  override val isGestureReady: Boolean
    get() = !state.isClosed

  override fun cancelGesture(token: CameraInputToken) {
    onGestureCancelled?.invoke()
  }

  override fun positionFromScreenLocation(offset: DpOffset): Position? = null

  override fun acquireGesture(): CameraInputToken =
    object : CameraInputToken {
      override var acceptsCommands = true
        private set

      override fun complete() {
        acceptsCommands = false
      }
    }

  override var onGestureCancelled: (() -> Unit)? = null


  override var onCameraNotch: ((RuntimeEventCameraNotch) -> Unit)? = null

  override val viewportSize: DpSize = DpSize(100.dp, 100.dp)

  private var time = 0.0

  override fun gestureTime(ageMillis: Double): Double = time.also { time += 1.0 }

  override fun gestureNow(): Double = time

  override fun setGestureSlops(slops: GestureSlops?) {
    this.slops = slops
  }

  override fun handleGesture(input: GestureInput, timeMs: Double): GestureResult {
    inputs += input
    return result(input)
  }

  companion object {
    val NoResult =
      GestureResult(
        handled = true,
        nextTick = GestureNextTick.NONE,
        nextTickMs = 0.0,
        boxZoomActive = false,
        boxZoom = ScreenBox(),
        events = emptyList(),
        pointerGestureActive = false,
      )
  }
}
