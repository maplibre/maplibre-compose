package org.maplibre.compose.interaction.internal

import org.maplibre.compose.interaction.MapInteractions

/** What the Compose input recognizers read: the map's [MapInteractions]. */
internal data class InputConfiguration(val interactions: MapInteractions) {
  val camera: CameraConfiguration
    get() = interactions.camera

  val callbacks: InteractionCallbacks
    get() = interactions.callbacks
}
