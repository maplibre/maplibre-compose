@file:OptIn(org.maplibre.compose.util.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.resource

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import org.maplibre.compose.logging.MapLog
import org.maplibre.compose.mlnffi.acquireMlnFfiNetworkMonitor
import org.maplibre.compose.mlnffi.createMlnFfiRuntimeHandle
import org.maplibre.nativeffi.ResourceProvider
import org.maplibre.nativeffi.RuntimeEventHandler
import org.maplibre.nativeffi.RuntimeHandle

/**
 * A MapLibre runtime together with its resource provider. Provider-owned request handles remain
 * valid until the provider releases them, even if a slow read outlasts the runtime.
 */
internal class MlnFfiRuntimeOwner
private constructor(
  val runtime: RuntimeHandle,
  private val provider: MlnFfiResourceProvider,
  private val networkMonitor: AutoCloseable,
) {

  /**
   * Stops the provider accepting reads, then releases the runtime and waits for its native
   * teardown. Request handles held by slower reads safely outlive the runtime and observe
   * cancellation.
   */
  suspend fun close() =
    withContext(NonCancellable) {
      try {
        provider.close()
        runtime.release().await()
      } finally {
        networkMonitor.close()
      }
    }

  companion object {
    /**
     * Creates a runtime and everything that hangs off it, or throws having released whatever it got
     * as far as. [what] names the runtime in log lines.
     */
    suspend fun open(
      rawCacheFile: Path?,
      userAgent: String?,
      getLogger: () -> MapLog?,
      what: String,
      resourceProviderFactory: MlnFfiResourceProviderFactory = ::MlnFfiResourceProvider,
      resourceConfig: MapResourceConfig = MapResourceConfig(),
      eventHandler: RuntimeEventHandler? = null,
    ): MlnFfiRuntimeOwner {
      val runtime = createMlnFfiRuntimeHandle(rawCacheFile, userAgent, getLogger)
      try {
        eventHandler?.let { runtime.setEventHandler(it).await() }
      } catch (error: Throwable) {
        runCatching { runtime.release().await() }.exceptionOrNull()?.let(error::addSuppressed)
        throw error
      }
      val networkMonitor =
        try {
          acquireMlnFfiNetworkMonitor()
        } catch (error: Throwable) {
          runCatching { runtime.release().await() }.exceptionOrNull()?.let(error::addSuppressed)
          throw error
        }
      val provider =
        try {
          resourceProviderFactory(getLogger, resourceConfig)
        } catch (error: Throwable) {
          runCatching { runtime.release().await() }.exceptionOrNull()?.let(error::addSuppressed)
          runCatching { networkMonitor.close() }.exceptionOrNull()?.let(error::addSuppressed)
          throw error
        }
      val owner = MlnFfiRuntimeOwner(runtime, provider, networkMonitor)
      return try {
        // Installed with the runtime rather than with the map. Runtime work runs in submission
        // order, so nothing can request a resource before the provider that serves it exists.
        runtime.discarding.setResourceProvider(ResourceProvider(callback = provider::handle))
        runtime.installRequestInterceptor(resourceConfig)
        getLogger()?.i { "Created the $what" }
        owner
      } catch (error: Throwable) {
        runCatching { owner.close() }.exceptionOrNull()?.let(error::addSuppressed)
        throw error
      }
    }
  }
}
