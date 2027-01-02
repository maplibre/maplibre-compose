package org.maplibre.compose.map.internal

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.logging.MapLogLevel
import org.maplibre.compose.logging.MapLogSource
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.nativeffi.CommandCompletion
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.RuntimeEvent
import org.maplibre.nativeffi.RuntimeEventPayload
import org.maplibre.nativeffi.Status
import org.maplibre.nativeffi.TileOperation

/** Logs what the engine reported about its own work, such as a resource that it couldn't load. */
internal fun logEngineWarning(message: () -> String) =
  MapLog.log(MapLogLevel.Warning, throwable = null, message, MapLogSource.Engine)

/**
 * Logs each part of the loaded style that the engine skipped while it parsed the style. Runs on
 * main, and logs nothing once the map is released.
 */
internal suspend fun MapHandle.logStyleWarnings() {
  if (isClosed) return
  val warnings =
    try {
      listStyleWarnings().await()
    } catch (error: MaplibreException) {
      if (!error.isCommandCancelled) MapLog.w(error) { "Could not read the style's warnings" }
      return
    }
  for (warning in Json.parseToJsonElement(warnings).jsonArray) {
    logEngineWarning { "Style warning: ${warning.jsonPrimitive.content}" }
  }
}

/** Logs a tile, glyph range, or sprite that failed to load. The map draws without it. */
internal fun RuntimeEvent.logResourceFailure() {
  val resource =
    when (val payload = payload) {
      is RuntimeEventPayload.TileAction -> {
        if (payload.value.operation != TileOperation.ERROR) return
        val tile = payload.value.tileId
        "tile ${tile.canonicalZ}/${tile.canonicalX}/${tile.canonicalY} of source " +
          "'${payload.value.sourceId}'"
      }
      is RuntimeEventPayload.Glyphs ->
        "glyphs ${payload.value.first}-${payload.value.last} of ${payload.value.fontStack}"
      is RuntimeEventPayload.Sprite -> "sprite '${payload.value.id}'"
      else -> return
    }
  logEngineWarning { "Could not load $resource: ${message.ifBlank { "unknown error" }}" }
}

/** Logs the failure of a command whose caller doesn't wait for it. [attempt] names the command. */
internal fun Completion<CommandCompletion>.logFailure(attempt: String) {
  asDeferred().invokeOnCompletion { error ->
    if (error != null && !error.isCommandCancelled) MapLog.w(error) { "Could not $attempt" }
  }
}

/** Whether a command failed only because its map closed or a newer command replaced it. */
internal val Throwable.isCommandCancelled: Boolean
  get() = this is CancellationException || (this as? MaplibreException)?.status == Status.CANCELLED
