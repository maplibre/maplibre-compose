package org.maplibre.compose.style

import org.maplibre.compose.layer.TestLayer
import org.maplibre.compose.source.Source
import org.maplibre.compose.style.internal.LayerDefinition
import org.maplibre.compose.style.internal.LayerInstallation
import org.maplibre.compose.style.internal.SourceDefinition
import org.maplibre.compose.style.internal.SourceInstallation
import org.maplibre.compose.style.internal.StyleBinding

internal fun StyleBinding.install(source: Source): SourceInstallation =
  SourceInstallation(this, source.definition())

internal fun StyleBinding.install(definition: SourceDefinition): SourceInstallation =
  SourceInstallation(this, definition)

internal fun StyleBinding.install(
  layer: TestLayer,
  beforeLayerId: String = "",
): LayerInstallation = LayerInstallation(this, layer.definition(), beforeLayerId)

internal fun StyleBinding.install(
  definition: LayerDefinition,
  beforeLayerId: String = "",
): LayerInstallation = LayerInstallation(this, definition, beforeLayerId)

internal fun StyleBinding.uninstall(source: Source) {
  removeSource(source.id)
}

internal fun StyleBinding.uninstall(layer: TestLayer) {
  removeLayer(layer.id)
}
