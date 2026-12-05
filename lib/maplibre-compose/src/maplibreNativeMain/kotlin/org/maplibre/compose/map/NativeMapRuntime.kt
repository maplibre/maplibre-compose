package org.maplibre.compose.map

import org.maplibre.compose.mlnffi.MlnFfiRuntimeOptions
import org.maplibre.compose.mlnffi.normalized
import org.maplibre.compose.offline.MlnFfiOfflineStorage
import org.maplibre.compose.offline.RuntimeBoundOfflineStorage

internal fun createNativeMapRuntime(options: MlnFfiRuntimeOptions): MapRuntime =
  createMlnFfiMapRuntime(options.normalized()) { owner, requireRuntimeOpen ->
    RuntimeBoundOfflineStorage(MlnFfiOfflineStorage(owner), requireRuntimeOpen)
  }
