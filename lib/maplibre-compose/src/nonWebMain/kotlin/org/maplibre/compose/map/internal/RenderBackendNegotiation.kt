package org.maplibre.compose.map.internal

import org.maplibre.compose.map.RenderBackend
import org.maplibre.compose.map.platformArchitecture
import org.maplibre.compose.map.platformOperatingSystem
import org.maplibre.compose.map.toMapRenderBackend

/**
 * The first of [bridges] whose producer the loaded FFI runtime provides and, when [requested] is
 * set, is [requested]. Null when none is.
 */
internal fun selectBridge(
  runtimeBackends: Set<MapRenderBackend>,
  bridges: List<RenderBackendPair>,
  requested: MapRenderBackend? = null,
): RenderBackendPair? = bridges.firstOrNull {
  it.producer in runtimeBackends && (requested == null || it.producer == requested)
}

/**
 * Validates the host's available bridges against the loaded FFI runtime and the application's
 * choice of backend.
 *
 * @param runtimeBackends what the loaded FFI runtime was built with, from
 *   `Maplibre.supportedRenderBackends()`
 * @param hostBridges what the bridge into the Compose host can carry, in preference order
 * @param requested the backend that `RenderOptions.renderBackend` chooses, or null for the first
 *   usable bridge
 * @param hostDescription names the host in diagnostics
 * @param operatingSystem for diagnostics, e.g. the `os.name` system property
 * @param architecture for diagnostics, e.g. the `os.arch` system property
 */
internal fun backendDiagnostic(
  runtimeBackends: Set<MapRenderBackend>,
  hostBridges: List<RenderBackendPair>,
  requested: MapRenderBackend?,
  hostDescription: String,
  operatingSystem: String,
  architecture: String,
): String? {
  if (selectBridge(runtimeBackends, hostBridges, requested) != null) return null
  val hostProducers = hostBridges.map { it.producer }.distinct()
  val cause =
    when {
      runtimeBackends.isEmpty() ->
        "No MapLibre Native FFI runtime is on the classpath. Add a runtimeOnly dependency on " +
          "the org.maplibre.compose:maplibre-compose-runtime-<platform> artifact for this " +
          "platform."
      requested != null && requested !in runtimeBackends ->
        "RenderOptions.renderBackend is $requested, but the MapLibre Native FFI runtime " +
          "renders only with ${runtimeBackends.describe()}. Choose one of those, or null for " +
          "the platform default."
      requested != null ->
        "RenderOptions.renderBackend is $requested, but $hostDescription bridges only " +
          "${hostProducers.describe()}. Choose one of those, or null for the platform default."
      else ->
        "The MapLibre Native FFI runtime renders with ${runtimeBackends.describe()}, but " +
          "$hostDescription bridges only ${hostProducers.describe()}."
    }

  return buildString {
    appendLine("MapLibre Compose could not use the host render backend.")
    appendLine(cause)
    appendLine("  operating system: $operatingSystem ($architecture)")
    appendLine("  FFI runtime backends: ${runtimeBackends.describe()}")
    appendLine("  requested backend: ${requested ?: "platform default"}")
    appendLine("  Compose host: $hostDescription")
    append("  available bridges: ${hostBridges.describe()}")
  }
}

/** The bridge a map renders through, and why it can't render when [diagnostic] is set. */
internal class RenderBackendSelection(
  /**
   * The selected bridge. When none is usable, the host's first bridge stands in, so a failed
   * selection still builds the session that the diagnostic is reported against.
   */
  val bridge: RenderBackendPair,
  /** Why the map can't render, or null when [bridge] is usable. */
  val diagnostic: String?,
)

/**
 * Selects the first of [hostBridges] that the loaded runtime provides and that renders with
 * [requested], when it is set.
 */
internal fun selectRenderBackend(
  runtimeBackends: Set<MapRenderBackend>,
  hostBridges: List<RenderBackendPair>,
  requested: RenderBackend?,
  hostDescription: String,
): RenderBackendSelection {
  val requestedBackend = requested?.toMapRenderBackend()
  return RenderBackendSelection(
    bridge = selectBridge(runtimeBackends, hostBridges, requestedBackend) ?: hostBridges.first(),
    diagnostic =
      backendDiagnostic(
        runtimeBackends = runtimeBackends,
        hostBridges = hostBridges,
        requested = requestedBackend,
        hostDescription = hostDescription,
        operatingSystem = platformOperatingSystem,
        architecture = platformArchitecture,
      ),
  )
}

private fun Set<*>.describe(): String =
  if (isEmpty()) "none" else sortedBy { it.toString() }.joinToString { it.toString() }

private fun List<*>.describe(): String = joinToString { it.toString() }
