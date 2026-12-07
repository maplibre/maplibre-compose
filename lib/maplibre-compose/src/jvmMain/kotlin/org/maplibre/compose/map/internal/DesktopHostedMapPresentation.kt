package org.maplibre.compose.map.internal

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.MapPresentationOwnerToken
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.RenderBackend

/** A map backed by MapLibre Native FFI, rendered through [hostFactory]. */
@Composable
internal fun rememberEngineComposeMapPresentation(
  hostFactory: MapHostFactory,
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
): ComposeMapPresentation? {
  // Safe to call from any thread: it only inspects what the loaded library was built with.
  val runtimeBackends = remember { loadRuntimeBackends() }
  val requestedBackend = options.renderOptions.renderBackend
  // A new backend choice re-creates the presentation, even when it selects the same bridge.
  return key(requestedBackend) {
    val hostSelection =
      remember(hostFactory, runtimeBackends) {
        selectHost(runtimeBackends, requestedBackend, hostFactory)
      }
    rememberEngineComposeMapPresentation(
      renderBackend = hostSelection.backends.producer,
      surface = { renderer, surfaceModifier, presentFrames ->
        when (val result = hostSelection.result) {
          is MapHostResult.Failed -> {
            DisposableEffect(result) {
              MapLog.e(result.cause) {
                "Desktop MapLibre Compose cannot present a map\n${result.diagnostic}"
              }
              onDispose {}
            }
            Box(surfaceModifier)
          }
          is MapHostResult.Created ->
            DesktopMapSurface(
              renderer = renderer,
              hostResult = result,
              modifier = surfaceModifier,
              presentFrames = presentFrames,
            )
        }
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
