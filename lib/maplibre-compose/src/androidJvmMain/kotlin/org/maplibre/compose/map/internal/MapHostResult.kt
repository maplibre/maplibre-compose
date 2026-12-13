package org.maplibre.compose.map.internal

/** The outcome of creating a texture host. */
internal sealed interface MapHostResult {
  /** A usable host. */
  data class Created(val host: MapHost) : MapHostResult

  /** This factory should have been able to create a host, but failed. */
  data class Failed(val diagnostic: String, val cause: Throwable? = null) : MapHostResult
}
