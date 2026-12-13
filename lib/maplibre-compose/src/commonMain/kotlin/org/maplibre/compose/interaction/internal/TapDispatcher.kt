package org.maplibre.compose.interaction.internal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickHandler
import org.maplibre.compose.interaction.ClickResult

internal enum class TapFamily {
  Tap,
  DoubleTap,
  SecondaryClick,
  LongPress;

  fun callback(callbacks: InteractionCallbacks): ClickHandler? =
    when (this) {
      Tap -> callbacks.click
      DoubleTap -> callbacks.doubleClick
      SecondaryClick,
      LongPress -> callbacks.longClick
    }
}

/** A recognized click keeps its map and layer targets valid across asynchronous feature queries. */
internal class ClickPath(
  val isValid: () -> Boolean,
  val deliver: suspend (ClickEvent) -> ClickResult,
)

/** One input node orders application delivery independently of continuous camera input. */
internal class TapDispatcher(
  scope: CoroutineScope,
  private val captureClickPath: (TapFamily) -> ClickPath?,
  private val currentCallbacks: () -> InteractionCallbacks,
) {
  private class Dispatch(val family: TapFamily, val path: ClickPath, val event: ClickEvent)

  private val queue = Channel<Dispatch>(Channel.UNLIMITED)

  init {
    scope.launch {
      try {
        for (dispatch in queue) {
          try {
            if (!dispatch.path.isValid()) continue
            // A callback that consumes the click stops the feature click handlers.
            val callback = dispatch.family.callback(currentCallbacks())
            val consumed = callback?.onClick(dispatch.event)?.consumed == true
            if (!consumed && dispatch.path.isValid()) {
              val _ = dispatch.path.deliver(dispatch.event)
            }
          } catch (cancelled: CancellationException) {
            // A lease-bound query can be cancelled without cancelling this attached input node.
            // Drop that dispatch.
            currentCoroutineContext().ensureActive()
            if (dispatch.path.isValid()) throw cancelled
          }
        }
      } finally {
        queue.cancel()
      }
    }
  }

  fun dispatch(family: TapFamily, event: ClickEvent, preCapturedPath: ClickPath? = null) {
    val path = preCapturedPath ?: captureClickPath(family) ?: return
    queue.trySend(Dispatch(family, path, event))
  }
}
