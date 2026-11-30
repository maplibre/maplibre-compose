package org.maplibre.compose.interaction.internal

import androidx.compose.ui.unit.DpOffset
import kotlinx.coroutines.CoroutineScope
import org.maplibre.compose.camera.internal.CameraInputTarget
import org.maplibre.compose.camera.internal.GestureInputTarget
import org.maplibre.compose.interaction.MapInteractions

internal actual class RecognizedMapInput
actual constructor(
  target: GestureInputTarget,
  captureClickPath: (TapFamily) -> ClickPath?,
  hasClickHandlers: (TapFamily) -> Boolean,
  currentInteractions: () -> MapInteractions,
  scope: CoroutineScope,
) {
  private val input =
    ComposeRecognizedMapInput(
      target as CameraInputTarget,
      captureClickPath,
      hasClickHandlers,
      currentInteractions,
      scope,
    )

  actual fun pan(delta: DpOffset) = input.pan(delta)

  actual fun scale(factor: Double, anchor: DpOffset?) = input.scale(factor, anchor)

  actual fun fling(velocity: DpOffset) = input.fling(velocity)

  actual fun click(offset: DpOffset) = input.click(offset)

  actual fun cancel() = input.cancel()
}
