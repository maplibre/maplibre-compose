package org.maplibre.compose.map.internal

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.util.concurrent.FutureTask
import org.maplibre.compose.logging.internal.MapLog

/**
 * Presents a map on Android [Surface]s through a render session whose graphics context MapLibre
 * creates and drives on its own worker.
 *
 * The session outlives each surface: losing the surface or stopping releases only the session's
 * target, and the next surface replaces it, so the map keeps its renderer and tiles. The session
 * paces its own frames to the display's vsync, within [maximumFps], from a Choreographer on a
 * MapLibre thread, so a busy main thread doesn't delay them. It keeps demanding frames while
 * Choreographer stops, such as on an Android Auto car screen while the phone display is off.
 *
 * Runs on the Android main thread. Surface callbacks and [close] may also come from other threads,
 * and wait for the main thread.
 */
internal class AndroidSurfaceController(
  renderer: MapRenderer,
  private val selection: AndroidBackendSelection,
  maximumFps: Int? = null,
  private val onFailure: (Throwable) -> Unit = {},
) : SurfaceController<Surface>(renderer, "Android", maximumFps), AutoCloseable {
  override val isClosed: Boolean
    get() = closed

  private val device = AndroidMapDevice(selection.backend)
  private val main = Handler(Looper.getMainLooper())

  private var preferredFps: Float? = null

  fun setPreferredFps(fps: Float?) {
    if (preferredFps == fps) return
    preferredFps = fps
    if (Build.VERSION.SDK_INT >= 30) {
      surface?.setFrameRate(fps ?: 0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
    }
  }

  fun surfaceCreated(surface: Surface, width: Int, height: Int, scaleFactor: Double) {
    onMain {
      if (Build.VERSION.SDK_INT >= 30) {
        preferredFps?.let { surface.setFrameRate(it, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT) }
      }
      attachSurface(MapExtent.fromPhysical(width, height, scaleFactor), surface)
    }
  }

  fun surfaceChanged(width: Int, height: Int, scaleFactor: Double) {
    onMain {
      // The session resizes its window's surface itself.
      resizeSurface(MapExtent.fromPhysical(width, height, scaleFactor))
    }
  }

  /** Releases the session's target before returning, and keeps the session for the next surface. */
  fun surfaceDestroyed() {
    if (closed) return
    tearDownOnMain {
      try {
        loseSurface()
      } catch (error: Throwable) {
        fail("Failed to destroy the Android map surface", error)
        throw error
      }
    }
  }

  override fun close() {
    if (closed) return
    tearDownOnMain {
      if (closed) return@tearDownOnMain
      try {
        detachSurface()
        closed = true
      } catch (error: Throwable) {
        fail("Failed to close the Android map surface", error)
        throw error
      }
    }
  }

  override fun isRenderThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

  override fun schedule(action: () -> Unit): Boolean = !closed && main.post(action)

  override fun <T> runAndWait(action: () -> T): T = postToMain(action).get()

  override fun renderTarget(surface: Surface, extent: MapExtent, generation: Long) =
    AndroidSurfaceTarget(surface, device, extent, generation)

  override fun onTerminalFailure(message: String, error: Throwable, releaseFailure: Throwable?) {
    if (releaseFailure == null && selection.fallBackAfterLoss(error, device.backend)) return
    releaseFailure?.let { MapLog.e(it) { "Failed to release the Android map surface" } }
    val _ = runCatching {
      renderer.close()
    }
      .onFailure { MapLog.e(it) { "Failed to close the Android map renderer" } }
    onFailure(IllegalStateException(message, error))
  }

  private fun onMain(action: () -> Unit) {
    if (isRenderThread()) action() else schedule(action)
  }

  /** Like [runAndWait], but drops a queued surface update while the caller waits. */
  private fun <T> tearDownOnMain(action: () -> T): T {
    if (isRenderThread()) return action()
    holdUpdatesForTeardown()
    return postToMain {
      resumeUpdatesAfterTeardown()
      action()
    }
      .get()
  }

  private fun <T> postToMain(action: () -> T): FutureTask<T> =
    FutureTask(action).also { check(main.post(it)) { "The Android main thread is shutting down" } }
}
