package org.maplibre.compose.map.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import org.maplibre.compose.map.MapPresentationOwnerToken
import org.maplibre.compose.map.MapState

@Composable @ReadOnlyComposable internal actual fun mapPresentationHostIdentity(): Any = Unit

@Composable
internal actual fun rememberComposeMapPresentation(
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
): ComposeMapPresentation? {
  val runtimeBackends = remember { loadRuntimeBackends() }
  val requestedBackend = options.renderOptions.renderBackend
  val selection =
    remember(runtimeBackends, requestedBackend) {
      selectAndroidRenderBackend(runtimeBackends, requestedBackend)
    }
  val renderMode = options.uiOptions.renderMode
  // A new backend choice re-creates the presentation, as a new render mode does.
  return key(renderMode, requestedBackend) {
    val renderBackend = selection.bridge.producer
    rememberEngineComposeMapPresentation(
      renderBackend = renderBackend,
      surface = { renderer, surfaceModifier, presentFrames ->
        key(renderMode, renderBackend) {
          AndroidMapSurface(
            renderer = renderer,
            backend = renderBackend,
            unavailable = selection.diagnostic,
            renderMode = renderMode,
            preferredFps = options.uiOptions.preferredFps,
            maximumFps = options.renderOptions.maximumFps,
            modifier = surfaceModifier,
            presentWindow = presentFrames,
            hasActiveOverlays = { state.hasActiveGeographicOverlays },
          )
        }
      },
      state = state,
      presentationOwner = presentationOwner,
      options = options,
    )
  }
}
