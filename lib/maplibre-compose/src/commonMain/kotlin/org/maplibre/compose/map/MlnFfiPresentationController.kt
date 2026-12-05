package org.maplibre.compose.map

import org.maplibre.compose.logging.MapLog
import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.mlnffi.MlnFfiFrameResult
import org.maplibre.compose.mlnffi.MlnFfiMapFrame
import org.maplibre.compose.mlnffi.MlnFfiMapHostSession
import org.maplibre.compose.mlnffi.MlnFfiRuntime
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.RenderSessionHandle

internal val MapRuntime.nativeOwner: MlnFfiRuntime
  get() = platformContext as MlnFfiRuntime

/**
 * Owns one host attachment's render session and GPU target borrows for [MlnFfiMapSession].
 *
 * `NativePresentation` waits for session operations on the host's renderer thread. The browser has
 * one thread, which can't wait, so `WebMlnFfiPresentation` finishes them in their completions.
 */
internal interface MlnFfiPresentationController {
  var backend: MapRenderBackend
  val host: MlnFfiMapHostSession?

  // Read by tests.
  val attachCount: Int
  val retargetCount: Int
  val resizeCount: Int
  val hasRenderedAFrame: Boolean

  fun onSurfaceAvailable(session: MlnFfiMapHostSession)

  fun onSurfaceLost(session: MlnFfiMapHostSession)

  fun releaseTarget(session: MlnFfiMapHostSession)

  fun requestRender()

  fun readySession(): RenderSessionHandle?

  fun render(
    host: MlnFfiMapHostSession,
    map: MapHandle,
    frame: MlnFfiMapFrame,
    captureProjection: Boolean,
  ): MlnFfiFrameResult

  suspend fun resume()

  suspend fun release(keepHost: Boolean = true)
}

internal expect fun createMlnFfiPresentation(
  backend: MapRenderBackend,
  isClosing: () -> Boolean,
  canRender: () -> Boolean,
  getLogger: () -> MapLog?,
  viewport: NativeViewport,
  onAttached: () -> Unit,
): MlnFfiPresentationController
