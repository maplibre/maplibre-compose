package org.maplibre.compose.map.internal

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import org.maplibre.compose.map.AppleMapPresentation
import org.maplibre.compose.map.MapPresentationOwnerToken
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MaplibreMapView

@Composable @ReadOnlyComposable internal actual fun mapPresentationHostIdentity(): Any = Unit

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
  return presentation.content(options) { session, clicks, canPresentFrames ->
    ComposeMapPresentation(
      session,
      clicks,
      { state.attachmentAuthority.setEngaged(session, it) },
    ) { modifier ->
      MapSurfaceContent(canPresentFrames, options, modifier) { surfaceModifier, revealSurface ->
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
