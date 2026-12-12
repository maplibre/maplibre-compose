package org.maplibre.compose.interaction

/**
 * When a feature row's click handler runs after a tap or click on one of its features.
 *
 * A second tap that follows the first one quickly can make a double tap, which zooms the map and
 * runs double-click handlers, or start a quick zoom. A tap is a click only when that does not
 * happen. [MapInteractions] describes which taps wait to find out.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
public enum class ClickTiming {
  /**
   * The handler does not wait for a second tap. It runs when the pointer lifts, as soon as the map
   * finds the row's feature under the tap. A second tap on the row's features is then another
   * click: it makes no double tap and starts no quick zoom. Use it for features that users tap
   * often, such as markers.
   *
   * A row that also has a double-click handler waits like [Deferred], so that it can receive double
   * clicks.
   */
  Instant,

  /**
   * The handler waits like a tap on the rest of the map: while a second tap could make a double tap
   * or a quick zoom, it runs once the double-tap interval, about 300 ms, has passed with no second
   * tap. A double tap or a quick zoom on the row's features works as it does on the rest of the
   * map, and runs no click handler. Use it for layers that cover much of the map, where users also
   * double tap to zoom.
   */
  Deferred,
}
