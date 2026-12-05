package org.maplibre.compose.interaction

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.maplibre.compose.camera.internal.CameraInputToken
import org.maplibre.compose.interaction.internal.GestureSlops
import org.maplibre.compose.interaction.internal.MapInputAttachment
import org.maplibre.compose.interaction.internal.NativeGestureTarget
import org.maplibre.compose.map.MapSnapshotRequest
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.PresentationTestAdapter
import org.maplibre.compose.map.viewportFor
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.GestureNextTick
import org.maplibre.nativeffi.GestureResult
import org.maplibre.nativeffi.ScreenBox
import org.maplibre.spatialk.geojson.Position

/**
 * A presented map whose gesture recognizer records the input that compose translates for it, and
 * answers with [result].
 */
internal class RecordingRecognizerTarget(private val state: MapState) :
  PresentationTestAdapter(), NativeGestureTarget {
  val inputs = mutableListOf<GestureInput>()
  var slops: GestureSlops? = null
    private set

  var result: (GestureInput) -> GestureResult = { NoResult }

  init {
    currentViewport = viewportFor(MapSnapshotRequest(DpSize(100.dp, 100.dp)))
    state.publishPresentation(state.reservePresentation(), this)
    state.attachmentAuthority.synchronizeCamera(this)
    state.inputAttachment =
      MapInputAttachment(
        target = this,
        captureClickPath = { null },
        hasClickHandlers = { false },
        interactions = { MapInteractions.Standard },
        setEngaged = { engaged -> state.attachmentAuthority.setEngaged(this, engaged) },
      )
  }

  override val isGestureReady: Boolean
    get() = !state.isClosed && currentViewport != null

  override fun cancelGesture(token: CameraInputToken) {
    onGestureCancelled?.invoke()
  }

  override fun positionFromScreenLocation(offset: DpOffset): Position? = null

  override fun observeInput(): Long = state.gestureAuthority.observeInput()

  override val inputGeneration: Long
    get() = state.gestureAuthority.generation

  override fun acquireGesture(): CameraInputToken = state.gestureAuthority.acquire(this)

  override var onGestureCancelled: (() -> Unit)? = null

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

  override fun tickGestures(timeMs: Double): GestureResult = NoResult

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
