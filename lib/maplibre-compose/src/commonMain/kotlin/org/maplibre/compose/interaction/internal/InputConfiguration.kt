package org.maplibre.compose.interaction.internal

import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions

/** What the Compose input node reads: the map's [GestureOptions] and [MapInteractions]. */
internal data class InputConfiguration(
  val gestureOptions: GestureOptions,
  val interactions: MapInteractions,
) {
  val callbacks: InteractionCallbacks
    get() = interactions.callbacks
}
