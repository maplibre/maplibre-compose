package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.map.internal.DesktopMapSurface
import org.maplibre.compose.map.internal.MapHostFactory
import org.maplibre.compose.map.internal.MapHostResult
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.compose.map.internal.selectRenderBackend

/** A map backed by MapLibre Native FFI, rendered through [hostFactory]. */
@Composable
internal fun rememberEngineComposeMapPresentation(
  hostFactory: MapHostFactory,
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
): ComposeMapPresentation? {
  val density = LocalDensity.current
  // Safe to call from any thread: it only inspects what the loaded library was built with.
  val runtimeBackends = remember { loadRuntimeBackends() }
  val scaleFactor = density.density.toDouble()
  val requestedBackend = options.renderOptions.renderBackend
  // A new backend choice re-creates the presentation, even when it selects the same bridge: a
  // failed selection has closed the renderer it was reported against.
  return key(requestedBackend) {
    val hostSelection =
      remember(hostFactory, runtimeBackends, scaleFactor) {
        selectHost(runtimeBackends, requestedBackend, hostFactory)
      }
    rememberEngineComposeMapPresentation(
      renderBackend = hostSelection.backends.producer,
      surface = { renderer, surfaceModifier, presentFrames ->
        DesktopMapSurface(
          renderer = renderer,
          hostResult = hostSelection.result,
          modifier = surfaceModifier,
          presentFrames = presentFrames,
        )
      },
      state = state,
      presentationOwner = presentationOwner,
      options = options,
    )
  }
}

/** The bridge a map selected, with the outcome of creating its host. */
private class MapHostSelection(
  val backends: RenderBackendPair,
  val result: MapHostResult,
)

private fun selectHost(
  runtimeBackends: Set<MapRenderBackend>,
  requested: RenderBackend?,
  factory: MapHostFactory,
): MapHostSelection {
  val selection =
    selectRenderBackend(
      runtimeBackends = runtimeBackends,
      hostBridges = factory.bridges,
      requested = requested,
      hostDescription = factory.description,
    )
  val backends = selection.bridge
  if (selection.diagnostic != null)
    return MapHostSelection(backends, MapHostResult.Failed(selection.diagnostic))

  return MapHostSelection(
    backends,
    try {
      factory.create(backends)
    } catch (error: Throwable) {
      rethrowIfFatal(error)
      MapHostResult.Failed("${factory.description} threw while creating a map host", error)
    },
  )
}
