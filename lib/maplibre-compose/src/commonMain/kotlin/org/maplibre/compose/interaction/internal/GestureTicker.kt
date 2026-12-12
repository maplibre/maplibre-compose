package org.maplibre.compose.interaction.internal

import androidx.compose.runtime.withFrameMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.GestureNextTick
import org.maplibre.nativeffi.GestureResult

/**
 * Ticks [target]'s recognizer when a result asks: every display frame while a delta eases or a
 * notch may come, or once at a time, as when a press may become a long press or idle deltas end.
 * Each tick's result goes to [onResult]. [scope] needs a frame clock.
 *
 * Results arrive with every pointer move and every tick, and most ask for the same tick as the one
 * before. Cancelling a coroutine builds an exception with a stack trace, so each wait serves every
 * request that it can and checks on waking whether it is still wanted.
 */
internal class GestureTicker(
  private val target: GestureInputTarget,
  private val scope: CoroutineScope,
  private val onResult: (GestureResult) -> Unit,
) {
  /** The tick that the last result asked for. */
  private var next = GestureNextTick.NONE

  /** When [next] is [GestureNextTick.AT], the time it asked for, on the recognizer's clock. */
  private var nextMs = 0.0

  /** Waits for display frames while [next] is [GestureNextTick.FRAME]. */
  private var frames: Job? = null

  /** Waits for [nextMs] while [next] is [GestureNextTick.AT]. */
  private var timer: Job? = null

  /** The time that [timer] wakes at. */
  private var timerMs = 0.0

  /** Replaces the scheduled tick with the one that [result] asks for. */
  fun schedule(result: GestureResult) {
    next = result.nextTick
    when (next) {
      GestureNextTick.FRAME -> if (frames?.isActive != true) frames = scope.launch { tickFrames() }
      GestureNextTick.AT -> {
        nextMs = result.nextTickMs
        // A timer that wakes no later than the new time waits again for the rest.
        if (timer?.isActive != true || timerMs > nextMs) {
          timer?.cancel()
          timerMs = nextMs
          timer = scope.launch { tickAt() }
        }
      }
    }
  }

  fun cancel() {
    next = GestureNextTick.NONE
    frames?.cancel()
    frames = null
    timer?.cancel()
    timer = null
  }

  private suspend fun tickFrames() {
    while (next == GestureNextTick.FRAME) {
      withFrameMillis {}
      if (next == GestureNextTick.FRAME) tick()
    }
  }

  private suspend fun tickAt() {
    while (next == GestureNextTick.AT) {
      val at = nextMs
      timerMs = at
      val wait = (at - target.gestureNow()).toLong()
      if (wait > 0L) delay(wait) else yield()
      if (next == GestureNextTick.AT && nextMs == at) tick()
    }
  }

  private fun tick() {
    val result = target.handleGesture(GestureInput.Tick, target.gestureTime())
    if (result == null) {
      next = GestureNextTick.NONE
      return
    }
    onResult(result)
    schedule(result)
  }
}
