package org.maplibre.compose.mlnffi

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.io.files.Path
import org.maplibre.compose.map.MapSnapshotException
import org.maplibre.compose.sources.MlnFfiTileSourceType
import org.maplibre.nativeffi.RuntimeHandle
import org.maplibre.nativeffi.RuntimeOptions

/** Dispatcher for blocking or off-main FFI work (IO on threaded platforms, Default on web). */
internal expect val MlnFfiBackgroundDispatcher: CoroutineDispatcher

/**
 * Creates a runtime with its cache in [cacheFile], or in memory where the platform has no cache
 * file. [userAgent] names the application in the runtime's HTTP requests outside the browser.
 */
internal expect suspend fun createMlnFfiRuntimeHandle(
  cacheFile: Path?,
  userAgent: String?,
): RuntimeHandle

/** Runtimes serve custom tile sources through the library's plugin source type. */
internal fun mlnFfiRuntimeOptions(cachePath: String, userAgent: String?): RuntimeOptions =
  RuntimeOptions(
    cachePath = cachePath,
    registry = MlnFfiTileSourceType.registry,
    userAgent = userAgent.orEmpty(),
  )

/**
 * Acquires platform network monitoring for the lifetime of a runtime, or returns a no-op closeable.
 */
internal expect fun acquireMlnFfiNetworkMonitor(): AutoCloseable

/**
 * Verifies that a MapLibre Native runtime is available for snapshotting.
 *
 * @throws MapSnapshotException if it is not.
 */
internal expect fun checkSnapshotterRuntimeAvailable()

/**
 * Verifies that [backends], the result of loading the runtime's render backends, offers one for
 * snapshotting.
 *
 * @throws MapSnapshotException with the load failure as its cause if loading failed, or if there is
 *   no backend.
 */
internal fun checkSnapshotterBackends(backends: Result<Set<MapRenderBackend>>) {
  val available = backends.getOrElse { error ->
    throw MapSnapshotException("Could not load the MapLibre Native FFI runtime", error)
  }
  if (available.isEmpty()) {
    throw MapSnapshotException("No MapLibre Native render backend is available")
  }
}
