package org.maplibre.compose.map.internal

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import org.maplibre.nativeffi.AnimationOptions
import org.maplibre.nativeffi.CameraTransitionHandler
import org.maplibre.nativeffi.MapHandle

/**
 * Starts camera transitions that resume their caller when native reports their end. Cancelling a
 * caller only withdraws it; the camera keeps moving, as on every platform.
 *
 * Native callbacks post to main after the final camera events, so camera state shows where the
 * transition ended before the caller resumes. Those events can reach main a task before the end,
 * and the caller resumes in a task after it, so a transition keeps [isMoving] true until its caller
 * has resumed, or until its end when the caller left first.
 */
internal class CameraTransitions(
  private val postToMain: (action: () -> Unit) -> Unit,
  /** Runs on main when [isMoving] turns false. */
  private val onRest: () -> Unit,
) {
  /** A started transition, which its caller [leaves][callerLeft] once it stops waiting. */
  inner class Transition(val id: ULong, val continuation: CancellableContinuation<Unit>) {
    private var ended = false
    private var left = false

    fun transitionEnded() {
      if (ended) return
      ended = true
      if (left) settle() else if (continuation.isActive) continuation.resume(Unit)
    }

    /** On main, once the caller resumes, however it resumes. */
    fun callerLeft() {
      left = true
      if (ended) settle()
    }

    private fun settle() {
      if (--moving == 0) onRest()
    }
  }

  private var nextId = 0uL
  private var moving = 0

  /** Whether a transition started here hasn't settled, even if the camera already shows its end. */
  val isMoving: Boolean
    get() = moving > 0

  /** Returns the started transition, or null if it didn't start. */
  fun start(
    map: MapHandle,
    animation: AnimationOptions,
    continuation: CancellableContinuation<Unit>,
    start: (MapHandle, AnimationOptions) -> Unit,
  ): Transition? {
    // Cancellation while this waits for the map must not start a native transition.
    if (!continuation.isActive) return null
    val transition = Transition(++nextId, continuation)
    try {
      start(
        map,
        animation.copy(
          transitionId = transition.id,
          endHandler =
            CameraTransitionHandler {
              postToMain { transition.transitionEnded() }
            },
        ),
      )
    } catch (error: Throwable) {
      // A rejected command never runs its end handler.
      if (continuation.isActive) continuation.resumeWithException(error)
      return null
    }
    moving++
    return transition
  }
}
