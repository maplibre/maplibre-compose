package org.maplibre.compose.map.internal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.MapPresentationOwnerToken
import org.maplibre.compose.map.MapState
import org.maplibre.nativeffi.getLibraryCapabilities
import org.maplibre.nativeffi.loadNativeLibrary

/** Test tag for the color shown until the first style has loaded. */
internal const val MapLoadPlaceholderTag = "maplibre-map-load-placeholder"

/** A map rendered by a platform surface that owns its presentation loop. */
@Composable
internal fun rememberEngineComposeMapPresentation(
  renderBackend: MapRenderBackend,
  surface: @Composable (MapRenderer, Modifier, Boolean) -> Unit,
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
): ComposeMapPresentation? {
  return mapPresentation(renderBackend, state, presentationOwner, options) {
    session,
    clicks,
    canPresentFrames ->
    ComposeMapPresentation(
      session,
      clicks,
      { state.attachmentAuthority.setEngaged(session, it) },
    ) { modifier ->
      MapSurfaceContent(canPresentFrames, options, modifier) { surfaceModifier, revealSurface ->
        surface(session, surfaceModifier, revealSurface)
      }
    }
  }
}

/** Draws the surface and its loading placeholder. Input belongs to their common parent. */
@Composable
internal fun MapSurfaceContent(
  canPresentFrames: Boolean,
  options: MapViewOptions,
  modifier: Modifier = Modifier,
  surface: @Composable (Modifier, Boolean) -> Unit,
) {
  val revealSurface = canPresentFrames
  Box(modifier) {
    surface(Modifier.fillMaxSize(), revealSurface)
    if (!revealSurface) MapLoadPlaceholder(options, Modifier.matchParentSize())
  }
}

@Composable
internal fun MapLoadPlaceholder(options: MapViewOptions, modifier: Modifier = Modifier) {
  Box(modifier.background(options.uiOptions.loadColor).testTag(MapLoadPlaceholderTag))
}

/**
 * Reports which backends the packaged MapLibre Native FFI runtime was built with. Empty rather than
 * throwing when no runtime is on the classpath; negotiation reports that as a diagnostic.
 */
internal fun loadRuntimeBackends(): Set<MapRenderBackend> =
  tryLoadRuntimeBackends().getOrElse { error ->
    MapLog.e(error) { "Could not load the MapLibre Native FFI runtime" }
    emptySet()
  }

/** The backends of the packaged MapLibre Native FFI runtime, or the error that loading it threw. */
internal fun tryLoadRuntimeBackends(): Result<Set<MapRenderBackend>> =
  try {
    loadNativeLibrary()
    val supported = getLibraryCapabilities().renderBackends
    // WebGPU is currently supported only by the browser FFI runtime, which no host here uses.
    Result.success(MapRenderBackend.entries.filterTo(mutableSetOf()) { it.flag in supported })
  } catch (error: Throwable) {
    rethrowIfFatal(error)
    Result.failure(error)
  }
