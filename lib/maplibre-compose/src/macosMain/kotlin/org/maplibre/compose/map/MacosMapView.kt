package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.maplibre.compose.mlnffi.MacosMlnFfiSurface
import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.mlnffi.appleRenderBackendDiagnostic

@Composable
internal actual fun mapPresentationHostIdentity(): Any =
  org.maplibre.compose.macos.LocalAppKitMapHost.current

@Composable
internal actual fun rememberComposeMapPresentation(
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
): ComposeMapPresentation? {
  val runtimeBackends = remember { loadRuntimeBackends(state.runtime.logger) }
  val requestedBackend = options.renderOptions.renderBackend
  val unavailable =
    remember(requestedBackend) { appleRenderBackendDiagnostic(runtimeBackends, requestedBackend) }
  return rememberMlnFfiComposeMapPresentation(
    renderBackend = MapRenderBackend.Metal,
    surface = { renderer, surfaceModifier, surfaceLogger, presentFrames ->
      MacosMlnFfiSurface(
        renderer = renderer,
        unavailable = unavailable,
        maximumFps = options.renderOptions.maximumFps,
        modifier = surfaceModifier,
        logger = surfaceLogger,
        presentWindow = presentFrames,
      )
    },
    state = state,
    presentationOwner = presentationOwner,
    options = options,
  )
}
