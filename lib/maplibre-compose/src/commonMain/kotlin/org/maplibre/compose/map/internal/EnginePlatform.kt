package org.maplibre.compose.map.internal

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.io.files.Path
import org.maplibre.compose.map.MapPlugin
import org.maplibre.compose.map.MapSnapshotException
import org.maplibre.compose.source.internal.TileSourceType
import org.maplibre.nativeffi.RegistryHandle
import org.maplibre.nativeffi.RuntimeHandle
import org.maplibre.nativeffi.RuntimeOptions

/** Dispatcher for blocking or off-main FFI work (IO on threaded platforms, Default on web). */
internal expect val EngineBackgroundDispatcher: CoroutineDispatcher

/** Resolves [cacheFile] once on platforms with a filesystem cache, or returns it unchanged. */
internal expect fun normalizeCacheFile(cacheFile: Path?): Path?

/**
 * Creates a runtime with its cache in [cacheFile], or in memory where the platform has no cache
 * file. [userAgent] names the application in the runtime's HTTP requests outside the browser.
 * [plugins] are installed into the runtime's registry before it opens, which accepts experimental
 * style members with [experimentalStyle].
 */
internal expect suspend fun createEngineRuntimeHandle(
  cacheFile: Path?,
  userAgent: String?,
  plugins: List<MapPlugin> = emptyList(),
  experimentalStyle: Boolean = false,
): RuntimeHandle

/** Runtimes serve custom tile sources and any configured plugins through [registry]. */
internal fun engineRuntimeOptions(
  cachePath: String,
  userAgent: String?,
  registry: RegistryHandle = TileSourceType.registry,
): RuntimeOptions =
  RuntimeOptions(
    cachePath = cachePath,
    registry = registry,
    userAgent = userAgent.orEmpty(),
  )

/**
 * Creates the offline storage of [runtime], or returns null where the platform has none.
 * [requireRuntimeOpen] throws once the owning map runtime has closed.
 */
internal expect fun createEngineOfflineStorage(
  runtime: EngineRuntime,
  requireRuntimeOpen: () -> Unit,
): AutoCloseable?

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
