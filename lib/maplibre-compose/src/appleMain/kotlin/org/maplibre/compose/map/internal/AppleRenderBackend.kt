package org.maplibre.compose.map.internal

import org.maplibre.compose.map.RenderBackend

/** The one bridge an Apple Metal layer presents. */
private val AppleMapBridges =
  listOf(RenderBackendPair(MapRenderBackend.Metal, ComposeRenderBackend.Metal))

/**
 * Why an Apple map can't render with [requested], or null when it can. Apple maps render only with
 * Metal.
 */
internal fun appleRenderBackendDiagnostic(
  runtimeBackends: Set<MapRenderBackend>,
  requested: RenderBackend?,
): String? =
  selectRenderBackend(
      runtimeBackends = runtimeBackends,
      hostBridges = AppleMapBridges,
      requested = requested,
      hostDescription = "the Apple Metal layer host",
    )
    .diagnostic
