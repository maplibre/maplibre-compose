package org.maplibre.compose.map.internal

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.dp
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.MapUiOptions
import org.maplibre.compose.map.RenderOptions

/** Shared presentation settings, independent of Compose UI hosting. */
@Immutable
internal data class MapViewOptions(
  val viewportInsets: PaddingValues = PaddingValues(0.dp),
  val cameraConstraints: CameraConstraints = CameraConstraints.Standard,
  val renderOptions: RenderOptions = RenderOptions.Standard,
  val gestureOptions: GestureOptions = GestureOptions.Standard,
  val interactions: MapInteractions = MapInteractions.None,
  val uiOptions: MapUiOptions = MapUiOptions.Standard,
)
