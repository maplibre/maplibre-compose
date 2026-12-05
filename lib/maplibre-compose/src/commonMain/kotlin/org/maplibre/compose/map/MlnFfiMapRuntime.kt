package org.maplibre.compose.map

import org.maplibre.compose.mlnffi.MlnFfiRuntime
import org.maplibre.compose.mlnffi.MlnFfiRuntimeOptions
import org.maplibre.compose.resource.MapResourceConfig

/**
 * Starts a [MapRuntime] backed by one [MlnFfiRuntime]. A null [MlnFfiRuntimeOptions.mainDispatcher]
 * means the platform's main dispatcher. [createOfflineStorage] creates the runtime's offline
 * storage, where the platform has one.
 */
internal fun createMlnFfiMapRuntime(
  options: MlnFfiRuntimeOptions,
  createOfflineStorage: ((owner: MlnFfiRuntime, requireRuntimeOpen: () -> Unit) -> AutoCloseable)? =
    null,
): MapRuntime {
  val resourceConfig =
    MapResourceConfig(options.requestInterceptor, options.resourceProvider, options.logger)
  val mainDispatcher = options.mainDispatcher ?: platformMainDispatcher()
  val owner = MlnFfiRuntime(options.copy(mainDispatcher = mainDispatcher), resourceConfig)
  val runtime =
    MapRuntime(
      mlnFfiRuntime = owner,
      closeResources = {
        owner.close()
        owner.awaitClosed()
      },
      logger = options.logger,
      createOfflineStorage = createOfflineStorage?.let { create -> { create(owner, it) } },
      mainDispatcher = mainDispatcher,
      createSnapshotterAdapter = { createNativeSnapshotterAdapter(owner) },
      resourceConfig = resourceConfig,
    )
  owner.onFailure = { runtime.close() }
  owner.start()
  return runtime
}
