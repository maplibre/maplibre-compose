package org.maplibre.compose.map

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
 * Runs [block] with direct access to the underlying MapLibre Native [MapHandle] on the runtime's
 * main dispatcher. Suspends until the map is attached.
 */
@DelicateMaplibreComposeApi
// Exposes maplibre-native-ffi bindings, which may change in minor releases.
@ExperimentalMaplibreComposeApi
public suspend fun <T> MapState.withPlatformMap(block: PlatformMapScope.() -> T): T {
  return withContext(runtime.mainDispatcher) {
    val attachment = attachmentAuthority.awaitAttachment()
    val session = attachment.adapter as MlnFfiMapSession
    if (!attachment.isLive) throw kotlinx.coroutines.CancellationException("The presentation ended")
    session.attachPresentation()
    if (!attachment.isLive) throw kotlinx.coroutines.CancellationException("The presentation ended")
    session.withPlatformMap(block)
  }
}
