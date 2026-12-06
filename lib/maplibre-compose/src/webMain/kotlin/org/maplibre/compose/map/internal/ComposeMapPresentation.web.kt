package org.maplibre.compose.map.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import org.maplibre.compose.map.MapPresentationOwnerToken
import org.maplibre.compose.map.MapState

@Composable @ReadOnlyComposable internal actual fun mapPresentationHostIdentity(): Any = Unit

@Composable
internal actual fun rememberComposeMapPresentation(
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
): ComposeMapPresentation? =
  rememberEngineComposeMapPresentation(
    renderBackend = MapRenderBackend.OpenGl,
    surface = { renderer, surfaceModifier, presentFrames ->
      WebComposeMapSurface(renderer, presentFrames, surfaceModifier)
    },
    state = state,
    presentationOwner = presentationOwner,
    options = options,
  )
