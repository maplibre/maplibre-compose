package org.maplibre.compose.interaction.internal

import androidx.compose.runtime.withFrameMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.maplibre.nativeffi.GestureNextTick
import org.maplibre.nativeffi.GestureResult

/**
 * Ticks [target]'s recognizer when a result asks: every display frame while a delta eases or a
 * notch may come, or once at a time, as when a press may become a long press or idle deltas end.
 * Each tick's result goes to [onResult]. [scope] needs a frame clock.
 */
internal class GestureTicker(
  private val target: NativeGestureTarget,
  private val scope: CoroutineScope,
  private val onResult: (GestureResult) -> Unit,
) {
  private var ticks: Job? = null

  /** Replaces the scheduled tick with the one that [result] asks for. */
  fun schedule(result: GestureResult) {
    ticks?.cancel()
    ticks =
      when (result.nextTick) {
        GestureNextTick.FRAME ->
          scope.launch {
            withFrameMillis {}
            tick()
          }
        GestureNextTick.AT ->
          scope.launch {
            delay((result.nextTickMs - target.gestureNow()).toLong().coerceAtLeast(0L))
            tick()
          }
        else -> null
      }
  }

  fun cancel() {
    ticks?.cancel()
    ticks = null
  }

  private fun tick() {
    val result = target.tickGestures(target.gestureTime()) ?: return
    onResult(result)
    schedule(result)
  }
}
