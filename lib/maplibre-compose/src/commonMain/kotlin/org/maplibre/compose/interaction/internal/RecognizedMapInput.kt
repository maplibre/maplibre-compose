package org.maplibre.compose.interaction.internal

import androidx.compose.ui.unit.DpOffset
import kotlinx.coroutines.CoroutineScope
import org.maplibre.compose.camera.internal.GestureInputTarget
import org.maplibre.compose.interaction.MapInteractions

/**
 * Applies gestures that a host recognized itself, in logical pixels, under the map's camera
 * authority. Each call is one complete gesture; a fling continues until its momentum ends or newer
 * input cancels it.
 */
internal expect class RecognizedMapInput(
  target: GestureInputTarget,
  captureClickPath: (TapFamily) -> ClickPath?,
  hasClickHandlers: (TapFamily) -> Boolean,
  currentInteractions: () -> MapInteractions,
  scope: CoroutineScope,
) {
  fun pan(delta: DpOffset)

  fun scale(factor: Double, anchor: DpOffset?)

  /** A release at [velocity], in dp per second, with the pan's momentum. */
  fun fling(velocity: DpOffset)

  fun click(offset: DpOffset)

  /** Revokes queued camera work and pending clicks when the presentation goes away. */
  fun cancel()
}
