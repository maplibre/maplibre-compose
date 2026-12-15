package org.maplibre.compose.map

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.UiComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.internal.MapInputHost
import org.maplibre.compose.map.internal.MapViewOptions
import org.maplibre.compose.map.internal.mapPresentationHostIdentity
import org.maplibre.compose.map.internal.rememberComposeMapPresentation
import org.maplibre.compose.overlay.MapOverlay
import org.maplibre.compose.overlay.MapOverlayHost
import org.maplibre.compose.overlay.MapOverlayScope
import org.maplibre.compose.overlay.include

/**
 * Displays [state] on a map surface.
 *
 * @param modifier The [Modifier] to apply to the map.
 * @param state The map to display. The caller controls the lifetime of a supplied [state].
 * @param viewportInsets The edges of the map that the app's own UI covers. The rest is the map's
 *   visible area: the camera's center appears at its
 *   [focus][org.maplibre.compose.camera.CameraPosition.focus] in that area, and fits and flights
 *   size themselves to it. A change applies at once and keeps the camera's center, so the center
 *   moves with the visible area. Overlay content reads the insets from
 *   [LocalViewportInsets][org.maplibre.compose.overlay.LocalViewportInsets].
 * @param cameraConstraints Limits on the zoom, pitch, and area that the camera can reach.
 * @param renderOptions How the map renders; see [RenderOptions].
 * @param gestureOptions Which camera movements gestures may make and how they behave; see
 *   [GestureOptions].
 * @param interactions How the app responds to clicks, feature hits, and gesture starts; see
 *   [MapInteractions].
 * @param uiOptions Settings for the Compose UI that shows the map; see [MapUiOptions].
 * @param overlay Compose UI drawn over the map. Its layout covers the whole map and adds no
 *   padding. A supplied block replaces [MapOverlay.Default].
 */
@Composable
public fun MaplibreMap(
  modifier: Modifier = Modifier,
  state: MapState = rememberMapState(),
  viewportInsets: PaddingValues = PaddingValues(0.dp),
  cameraConstraints: CameraConstraints = CameraConstraints.Standard,
  renderOptions: RenderOptions = RenderOptions.Standard,
  gestureOptions: GestureOptions = GestureOptions.Standard,
  interactions: MapInteractions = MapInteractions.None,
  uiOptions: MapUiOptions = MapUiOptions.Standard,
  overlay: @Composable @UiComposable MapOverlayScope.() -> Unit = {
    include(MapOverlay.Default)
  },
) {
  if (LocalInspectionMode.current) {
    Box(modifier = modifier.fillMaxSize().background(Color.Gray))
    return
  }

  val presentationHostIdentity = mapPresentationHostIdentity()
  val presentationOwner = remember(state) { MapPresentationOwnerToken() }
  val mapViewOptions =
    MapViewOptions(
      viewportInsets = viewportInsets,
      cameraConstraints = cameraConstraints,
      renderOptions = renderOptions,
      gestureOptions = gestureOptions,
      interactions = interactions,
      uiOptions = uiOptions,
    )
  key(state, presentationHostIdentity) {
    val presentation = rememberComposeMapPresentation(state, presentationOwner, mapViewOptions)
    MapInputHost(state, mapViewOptions, presentation, modifier.fillMaxSize()) {
      MapOverlayHost(
        overlay = overlay,
        mapState = state,
        viewportInsets = viewportInsets,
        modifier = Modifier.matchParentSize().focusGroup(),
      )
    }
  }
}
