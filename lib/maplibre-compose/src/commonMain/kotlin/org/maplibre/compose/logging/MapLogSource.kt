package org.maplibre.compose.logging

import androidx.compose.runtime.Immutable

/**
 * The component that produced a [MapLogRecord].
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface MapLogSource {
  /** MapLibre Compose itself. */
  public data object Library : MapLogSource

  /** The MapLibre engine that renders the map. */
  public data object Engine : MapLogSource
}

/**
 * Keeps [MapLogSource] open: callers' `when` needs an `else` branch. The library never reports it.
 */
internal data object UnspecifiedMapLogSource : MapLogSource
