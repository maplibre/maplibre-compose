package org.maplibre.compose.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.maplibre.compose.util.DelicateMaplibreComposeApi
import org.maplibre.compose.util.ExperimentalMaplibreComposeApi
import org.maplibre.nativeffi.MapHandle

/** Provides the borrowed MapLibre Native map for one [MapState.withPlatformMap] callback. */
@DelicateMaplibreComposeApi
// Exposes maplibre-native-ffi bindings, which may change in minor releases.
@ExperimentalMaplibreComposeApi
public class PlatformMapScope internal constructor(public val map: MapHandle)

/**
 * Runs [block] with this logical map's maplibre-native-ffi [MapHandle].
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
public suspend fun <T> MapState.withPlatformMap(block: PlatformMapScope.() -> T): T {
  return withContext(runtime.mainDispatcher) {
    val attachment = attachmentAuthority.awaitAttachment()
    val session = attachment.adapter as MlnFfiMapSession
    if (!attachment.isLive) throw CancellationException("The presentation ended")
    session.attachPresentation()
    if (!attachment.isLive) throw CancellationException("The presentation ended")
    session.withPlatformMap(block)
  }
}
