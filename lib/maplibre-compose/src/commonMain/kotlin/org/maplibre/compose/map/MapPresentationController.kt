package org.maplibre.compose.map

import org.maplibre.compose.map.internal.FrameResult
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapHostSession
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.RenderSessionHandle

/**
 * Owns one host attachment's render session and GPU target borrows for [MapSession].
 *
 * `NonWebPresentationController` waits for session operations on the host's renderer thread. The
 * browser has one thread, which can't wait, so `WebPresentationController` finishes them in their
 * completions.
 */
internal interface MapPresentationController {
  var backend: MapRenderBackend
  val host: MapHostSession?

  // Read by tests.
  val attachCount: Int
  val retargetCount: Int
  val resizeCount: Int
  val hasRenderedAFrame: Boolean

  fun onSurfaceAvailable(session: MapHostSession)

  fun onSurfaceLost(session: MapHostSession)

  fun releaseTarget(session: MapHostSession)

  fun requestRender()

  fun readySession(): RenderSessionHandle?

  fun render(
    host: MapHostSession,
    map: MapHandle,
    frame: MapFrame,
    captureProjection: Boolean,
  ): FrameResult

  suspend fun resume()

  suspend fun release(keepHost: Boolean = true)
}

internal expect fun createPresentationController(
  backend: MapRenderBackend,
  isClosing: () -> Boolean,
  canRender: () -> Boolean,
  viewport: MapViewport,
  onAttached: () -> Unit,
): MapPresentationController
