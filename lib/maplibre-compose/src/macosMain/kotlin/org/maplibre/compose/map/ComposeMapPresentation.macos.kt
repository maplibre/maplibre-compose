package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.maplibre.compose.map.internal.MacosMapSurface
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.appleRenderBackendDiagnostic

@Composable internal actual fun mapPresentationHostIdentity(): Any = LocalAppKitMapHost.current

@Composable
internal actual fun rememberComposeMapPresentation(
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
): ComposeMapPresentation? {
  val runtimeBackends = remember { loadRuntimeBackends() }
  val requestedBackend = options.renderOptions.renderBackend
  val unavailable =
    remember(requestedBackend) { appleRenderBackendDiagnostic(runtimeBackends, requestedBackend) }
  return rememberEngineComposeMapPresentation(
    renderBackend = MapRenderBackend.Metal,
    surface = { renderer, surfaceModifier, presentFrames ->
      MacosMapSurface(
        renderer = renderer,
        unavailable = unavailable,
        maximumFps = options.renderOptions.maximumFps,
        modifier = surfaceModifier,
        presentWindow = presentFrames,
      )
    },
    state = state,
    presentationOwner = presentationOwner,
    options = options,
  )
}
