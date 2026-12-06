package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import org.maplibre.compose.map.internal.MapRenderBackend

@Composable internal actual fun mapPresentationHostIdentity(): Any = Unit

@Composable
internal actual fun rememberComposeMapPresentation(
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
): ComposeMapPresentation? =
  rememberEngineComposeMapPresentation(
    renderBackend = MapRenderBackend.OpenGl,
    surface = ::WebComposeMapSurface,
    state = state,
    presentationOwner = presentationOwner,
    options = options,
  )
