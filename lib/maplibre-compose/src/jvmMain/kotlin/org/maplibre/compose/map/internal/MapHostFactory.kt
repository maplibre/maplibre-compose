package org.maplibre.compose.map.internal

/** Creates the [MapHost] that backs a map. */
internal interface MapHostFactory {
  /** A short description of this factory, used in diagnostics. */
  val description: String

  /**
   * The producer/consumer combinations this factory can bridge on the current machine, in
   * preference order. The bridge the map uses is the first whose producer the FFI runtime provides
   * and, when `RenderOptions.renderBackend` is set, renders with that backend.
   */
  val bridges: List<RenderBackendPair>

  /**
   * Creates a host for [backends], one of [bridges]. Prefer returning [MapHostResult.Failed] over
   * throwing, so the failure reaches the user as a diagnostic.
   */
  fun create(backends: RenderBackendPair): MapHostResult
}

/** The outcome of [MapHostFactory.create]. */
internal sealed interface MapHostResult {
  /** A usable host. */
  data class Created(val host: MapHost) : MapHostResult

  /** This factory should have been able to create a host, but failed. */
  data class Failed(val diagnostic: String, val cause: Throwable? = null) : MapHostResult
}
