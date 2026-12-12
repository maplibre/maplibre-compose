@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.map.internal

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import org.maplibre.compose.logging.internal.EngineLogBridge
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.MapPlugin
import org.maplibre.compose.network.MapConnectivity
import org.maplibre.compose.offline.EngineOfflineStorage
import org.maplibre.compose.source.internal.TileSourceType
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.RuntimeHandle
import org.maplibre.nativeffi.Status

internal actual val EngineBackgroundDispatcher: CoroutineDispatcher = Dispatchers.IO

internal actual fun normalizeCacheFile(cacheFile: Path?): Path? =
  cacheFile?.let(::normalizeCachePath)

internal actual suspend fun createEngineRuntimeHandle(
  cacheFile: Path?,
  userAgent: String?,
  plugins: List<MapPlugin>,
): RuntimeHandle {
  val normalizedFile = cacheFile?.let(::normalizeCachePath)
  if (normalizedFile != null) {
    // MapLibre opens the database as the runtime is created, and fails if the directory is missing.
    runCatching { normalizedFile.parent?.let { SystemFileSystem.createDirectories(it) } }
      .onFailure { MapLog.w(it) { "Could not create the MapLibre cache directory" } }
  }
  EngineLogBridge.ensureInstalled()
  MapConnectivity.syncToEngine()
  return TileSourceType.withRegistry(plugins) { registry ->
    if (normalizedFile == null) {
      RuntimeHandle.create(engineRuntimeOptions(cachePath = "", userAgent, registry))
    } else {
      try {
        RuntimeHandle.create(engineRuntimeOptions(normalizedFile.toString(), userAgent, registry))
      } catch (error: MaplibreException) {
        if (error.status != Status.INVALID_ARGUMENT) throw error
        MapLog.w(error) {
          "Could not open the MapLibre cache database $normalizedFile; the cache and offline " +
            "packs stay in memory until the runtime closes"
        }
        RuntimeHandle.create(engineRuntimeOptions(cachePath = "", userAgent, registry))
      }
    }
  }
}

internal actual fun createEngineOfflineStorage(
  runtime: EngineRuntime,
  requireRuntimeOpen: () -> Unit,
): AutoCloseable? = EngineOfflineStorage(runtime, requireRuntimeOpen)

internal actual fun checkSnapshotterRuntimeAvailable() =
  checkSnapshotterBackends(tryLoadRuntimeBackends())
