package org.maplibre.compose.map.internal

/** The outcome of creating a texture host. */
internal sealed interface MapHostResult {
  /**
   * A usable host, plus an optional one-shot fallback factory used when GPU memory sharing proves
   * unavailable on this machine.
   */
  data class Created(
    val host: MapHost,
    val createFallback: ((cause: Throwable) -> MapHost)? = null,
  ) : MapHostResult

  /** This factory should have been able to create a host, but failed. */
  data class Failed(val diagnostic: String, val cause: Throwable? = null) : MapHostResult
}
