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
 */
internal class CameraTransitions(private val postToMain: (action: () -> Unit) -> Unit) {
  private var nextId = 0uL

  fun start(
    map: MapHandle,
    animation: AnimationOptions,
    continuation: CancellableContinuation<Unit>,
    start: (MapHandle, AnimationOptions) -> Unit,
  ) {
    // Cancellation while this waits for the map must not start a native transition.
    if (!continuation.isActive) return
    var ended = false
    try {
      start(
        map,
        animation.copy(
          transitionId = ++nextId,
          endHandler =
            CameraTransitionHandler {
              postToMain {
                if (ended) return@postToMain
                ended = true
                if (continuation.isActive) continuation.resume(Unit)
              }
            },
        ),
      )
    } catch (error: Throwable) {
      // A rejected command never runs its end handler.
      if (continuation.isActive) continuation.resumeWithException(error)
    }
  }
}
