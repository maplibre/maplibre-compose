package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import org.maplibre.compose.mlnffi.AndroidMlnFfiSurface
import org.maplibre.compose.mlnffi.selectAndroidRenderBackend

@Composable internal actual fun mapPresentationHostIdentity(): Any = Unit

@Composable
internal actual fun rememberComposeMapPresentation(
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
): ComposeMapPresentation? {
  val logger = state.runtime.logger
  val runtimeBackends = remember { loadRuntimeBackends(logger) }
  val requestedBackend = options.renderOptions.renderBackend
  val selection =
    remember(runtimeBackends, requestedBackend) {
      selectAndroidRenderBackend(runtimeBackends, requestedBackend)
    }
  val renderMode = options.uiOptions.renderMode
  // A new backend choice re-creates the presentation, as a new render mode does.
  return key(renderMode, requestedBackend) {
    val renderBackend = selection.bridge.producer
    rememberMlnFfiComposeMapPresentation(
      renderBackend = renderBackend,
      surface = { renderer, surfaceModifier, surfaceLogger, presentFrames ->
        key(renderMode, renderBackend) {
          AndroidMlnFfiSurface(
            renderer = renderer,
            backend = renderBackend,
            unavailable = selection.diagnostic,
            renderMode = renderMode,
            maximumFps = options.renderOptions.maximumFps,
            modifier = surfaceModifier,
            logger = surfaceLogger,
            presentWindow = presentFrames,
          )
        }
      },
      state = state,
      presentationOwner = presentationOwner,
      options = options,
    )
  }
}
