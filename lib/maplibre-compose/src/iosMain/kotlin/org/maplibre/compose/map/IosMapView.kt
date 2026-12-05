package org.maplibre.compose.map

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView

@Composable internal actual fun mapPresentationHostIdentity(): Any = Unit

@Composable
internal actual fun rememberComposeMapPresentation(
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
): ComposeMapPresentation? {
  val presentation =
    remember(state, presentationOwner) {
      AppleMapPresentation(state, presentationOwner, options)
    }
  DisposableEffect(presentation) { onDispose { presentation.close() } }
  ObserveLifecycleStarted(presentation) { started ->
    if (!state.isClosed && !presentation.isClosed) presentation.isActive = started
  }
  return presentation.Content(options) { session, clicks, canPresentFrames ->
    ComposeMapPresentation(
      session,
      clicks,
      { state.attachmentAuthority.setEngaged(session, it) },
    ) { modifier ->
      MlnFfiMapSurfaceContent(canPresentFrames, options, modifier) { surfaceModifier, revealSurface
        ->
        if (revealSurface) {
          UIKitView(
            modifier = surfaceModifier,
            factory = { MaplibreMapView(presentation).apply { userInteractionEnabled = false } },
            onRelease = { it.detach() },
            properties =
              UIKitInteropProperties(isInteractive = false, isNativeAccessibilityEnabled = false),
          )
        } else {
          Box(surfaceModifier)
        }
      }
    }
  }
}
