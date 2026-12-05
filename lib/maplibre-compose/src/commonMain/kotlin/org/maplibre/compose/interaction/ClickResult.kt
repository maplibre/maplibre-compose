package org.maplibre.compose.interaction

import org.maplibre.compose.layers.FeaturesClickHandler

/**
 * Whether map click handling continues after a map callback or [FeaturesClickHandler].
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 *
 * This controls delivery to the map's click handlers. It doesn't change what the gesture does to
 * the camera, such as a double tap's zoom, and it does not control Compose pointer propagation or
 * pass input to parent composables.
 */
public enum class ClickResult(internal val consumed: Boolean) {
  /** Stop map click handling: the remaining layers' handlers don't get the click. */
  Consume(true),

  /** Continue to the next map click handler. */
  Pass(false),
}
