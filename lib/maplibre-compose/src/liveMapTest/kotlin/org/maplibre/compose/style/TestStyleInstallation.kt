package org.maplibre.compose.style

import org.maplibre.compose.layers.TestLayer
import org.maplibre.compose.sources.Source

internal fun MlnFfiStyleBinding.install(source: Source): SourceInstallation =
  SourceInstallation(this, source.definition())

internal fun MlnFfiStyleBinding.install(definition: SourceDefinition): SourceInstallation =
  SourceInstallation(this, definition)

internal fun MlnFfiStyleBinding.install(
  layer: TestLayer,
  beforeLayerId: String = "",
): LayerInstallation = LayerInstallation(this, layer.definition(), beforeLayerId)

internal fun MlnFfiStyleBinding.install(
  definition: LayerDefinition,
  beforeLayerId: String = "",
): LayerInstallation = LayerInstallation(this, definition, beforeLayerId)

internal fun MlnFfiStyleBinding.uninstall(source: Source) {
  removeSource(source.id)
}

internal fun MlnFfiStyleBinding.uninstall(layer: TestLayer) {
  removeLayer(layer.id)
}
