package org.maplibre.compose.map

import org.maplibre.compose.mlnffi.MapRenderBackend

internal actual fun packagedRenderBackends(): Set<MapRenderBackend> =
  checkNotNull(MapRenderBackend::class.java.classLoader) { "The library has no class loader" }
    .getResources(PackagedRenderBackendResource)
    .toList()
    .flatMapTo(mutableSetOf()) { url ->
      url.readText().lineSequence().mapNotNull { name ->
        MapRenderBackend.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
      }
    }
