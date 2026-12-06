package org.maplibre.compose.style.internal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.serialization.json.JsonElement
import org.maplibre.compose.logging.internal.MapLog

/**
 * The engine's outcome for one structural write: adding, removing, or moving a source, layer, or
 * image. It completes on main once the engine has run the write, and fails with
 * [StyleMutationException] when the engine rejected it.
 */
internal typealias StyleCommand = Deferred<Unit>

internal fun acceptedStyleCommand(): StyleCommand = CompletableDeferred(Unit)

internal fun rejectedStyleCommand(error: StyleMutationException): StyleCommand =
  CompletableDeferred<Unit>().apply { completeExceptionally(error) }

/**
 * Runs [onRejected] on main if the engine rejects this write. A write that succeeds, or whose
 * caller cancelled, runs nothing.
 */
internal fun StyleCommand.onRejected(onRejected: (StyleMutationException) -> Unit) {
  invokeOnCompletion { error -> if (error is StyleMutationException) onRejected(error) }
}

/** Reports an engine error from a style mutation. */
internal class StyleMutationException(message: String?, cause: Throwable?) :
  RuntimeException(message, cause)

/**
 * Reports a write that the engine rejected. [target] names what kept its previous value, such as
 * `The light`; [value] is what the engine refused, or null when the write carried none.
 */
internal fun reportRejectedStyleWrite(
  target: String,
  value: JsonElement?,
  error: StyleMutationException,
) {
  MapLog.w(error) { "$target kept its previous value: MapLibre rejected ${value ?: "the write"}." }
}
