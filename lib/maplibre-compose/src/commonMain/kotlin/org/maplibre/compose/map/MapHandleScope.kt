package org.maplibre.compose.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.nativeffi.MapHandle

/** Provides the borrowed MapLibre map handle for one [MapState.withMapHandle] callback. */
@DelicateMaplibreComposeApi
// Exposes maplibre-native-ffi bindings, which may change in minor releases.
@ExperimentalMaplibreComposeApi
public class MapHandleScope internal constructor(public val map: MapHandle) {
  override fun toString(): String = "MapHandleScope(map=$map)"
}

/**
 * Runs [block] with the maplibre-native-ffi [MapHandle] of the MapLibre map behind this state.
 *
 * Suspends until a map is presented, then runs [block] synchronously on the runtime's main
 * dispatcher. The map is borrowed for [block]: use the handle only during [block], and don't close
 * it. Kotlin cannot prevent retention.
 *
 * The map runs each command or query in call order and returns a `Completion` that completes once
 * it has run, so [block] submits work without waiting for it. Wait for a `Completion` with
 * `await()` after [block] returns. Cancelling before [block] starts prevents it from running.
 *
 * maplibre-native-ffi types may change in any minor release, so this function also requires opt-in
 * to [ExperimentalMaplibreComposeApi].
 *
 * Sources and layers that [block] adds, removes, or moves are not reflected in [MapState.style]'s
 * sources and layers, and style content may replace them. Use the style API to change content that
 * the library tracks.
 *
 * @throws IllegalStateException if the map is already closed.
 * @throws CancellationException if the map closes or its presentation ends before [block] starts.
 */
@DelicateMaplibreComposeApi
// Exposes maplibre-native-ffi bindings, which may change in minor releases.
@ExperimentalMaplibreComposeApi
public suspend fun <T> MapState.withMapHandle(block: MapHandleScope.() -> T): T {
  return withContext(runtime.mainDispatcher) {
    val attachment = attachmentAuthority.awaitAttachment()
    val session = attachment.session
    if (!attachment.isLive) throw CancellationException("The presentation ended")
    session.attachPresentation()
    if (!attachment.isLive) throw CancellationException("The presentation ended")
    session.withMapHandle(block)
  }
}
