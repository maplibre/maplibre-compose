package org.maplibre.compose.map.internal

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.io.files.Path
import org.maplibre.compose.logging.internal.EngineLogBridge
import org.maplibre.compose.map.MapPlugin
import org.maplibre.compose.network.MapConnectivity
import org.maplibre.compose.source.internal.TileSourceType
import org.maplibre.nativeffi.RuntimeHandle
import org.maplibre.nativeffi.loadWasmModule

internal actual val EngineBackgroundDispatcher: CoroutineDispatcher = Dispatchers.Default

internal actual fun normalizeCacheFile(cacheFile: Path?): Path? = cacheFile

internal actual suspend fun createEngineRuntimeHandle(
  cacheFile: Path?,
  userAgent: String?,
  plugins: List<MapPlugin>,
): RuntimeHandle {
  loadWasmModule()
  EngineLogBridge.ensureInstalled()
  MapConnectivity.syncToEngine()
  // Browsers keep no cache database and send their own User-Agent.
  return TileSourceType.withRegistry(plugins) { registry ->
    RuntimeHandle.create(engineRuntimeOptions(cachePath = "", userAgent = null, registry))
  }
}

internal actual fun createEngineOfflineStorage(
  runtime: EngineRuntime,
  requireRuntimeOpen: () -> Unit,
): AutoCloseable? = null

internal actual fun checkSnapshotterRuntimeAvailable() = Unit
