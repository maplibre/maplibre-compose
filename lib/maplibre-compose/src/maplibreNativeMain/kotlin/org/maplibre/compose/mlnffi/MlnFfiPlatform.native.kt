@file:OptIn(org.maplibre.compose.util.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.mlnffi

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import org.maplibre.compose.logging.MapLog
import org.maplibre.compose.map.MapSnapshotException
import org.maplibre.compose.map.tryLoadRuntimeBackends
import org.maplibre.compose.resource.MapConnectivity
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.RuntimeHandle
import org.maplibre.nativeffi.Status

internal actual val MlnFfiBackgroundDispatcher: CoroutineDispatcher = Dispatchers.IO

internal actual suspend fun createMlnFfiRuntimeHandle(
  cacheFile: Path?,
  userAgent: String?,
  getLogger: () -> MapLog?,
): RuntimeHandle {
  val normalizedFile = cacheFile?.let(::normalizeMlnFfiPath)
  if (normalizedFile != null) {
    // MapLibre opens the database as the runtime is created, and fails if the directory is missing.
    runCatching { normalizedFile.parent?.let { SystemFileSystem.createDirectories(it) } }
      .onFailure { getLogger()?.w(it) { "Could not create the MapLibre cache directory" } }
  }
  MlnFfiLogBridge.ensureInstalled()
  if (normalizedFile == null)
    return RuntimeHandle.create(mlnFfiRuntimeOptions(cachePath = "", userAgent))
  return try {
    RuntimeHandle.create(mlnFfiRuntimeOptions(normalizedFile.toString(), userAgent))
  } catch (error: MaplibreException) {
    if (error.status != Status.INVALID_ARGUMENT) throw error
    getLogger()?.w(error) {
      "Could not open the MapLibre cache database $normalizedFile; the cache and offline packs " +
        "stay in memory until the runtime closes"
    }
    RuntimeHandle.create(mlnFfiRuntimeOptions(cachePath = "", userAgent))
  }
}

internal actual fun acquireMlnFfiNetworkMonitor(): AutoCloseable = MapConnectivity.acquireMonitor()

internal actual fun checkSnapshotterRuntimeAvailable() {
  val available =
    tryLoadRuntimeBackends().getOrElse { error ->
      throw MapSnapshotException("Could not load the MapLibre Native FFI runtime", error)
    }
  if (available.isEmpty()) {
    throw MapSnapshotException("No MapLibre Native render backend is available")
  }
}

/** Uses one stable lexical identity for a cache database without requiring it to exist yet. */
internal fun MlnFfiRuntimeOptions.normalized(): MlnFfiRuntimeOptions {
  val file = cacheFile ?: return this
  val normalizedFile = normalizeMlnFfiPath(file)
  return if (normalizedFile == file) this else copy(cacheFile = normalizedFile)
}
