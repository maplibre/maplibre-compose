package org.maplibre.compose.mlnffi

import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.util.concurrent.FutureTask
import kotlin.time.Duration
import org.maplibre.compose.logging.MapLog
import org.maplibre.compose.map.MapExtent
import org.maplibre.nativeffi.FramePacingOptions

/**
 * Presents a map on Android [Surface]s through a render session whose graphics context MapLibre
 * creates and drives on its own worker.
 *
 * The session outlives each surface: losing the surface or stopping releases only the session's
 * target, and the next surface replaces it, so the map keeps its renderer and tiles. The session
 * paces its own frames to the main thread's Choreographer, within [maximumFps], and keeps demanding
 * them while Choreographer stops, such as on an Android Auto car screen while the phone display is
 * off.
 *
 * Runs on the Android main thread. Surface callbacks and [close] may also come from other threads,
 * and wait for the main thread.
 */
internal class AndroidMlnFfiSurfaceController(
  renderer: MlnFfiMapRenderer,
  private val backend: MapRenderBackend,
  logger: MapLog?,
  maximumFps: Int? = null,
  private val onFailure: (Throwable) -> Unit = {},
) :
  MlnFfiSurfaceRenderLoop<Surface>(
    renderer,
    logger,
    "Android",
    // The session's pacing keeps the frame-rate limit.
    maximumFps = null,
    followsFrameClock = true,
    retainsSessionAcrossSurfaces = true,
  ),
  AutoCloseable {
  override val isClosed: Boolean
    get() = closed

  override val backends = RenderBackendPair(backend, ComposeRenderBackend.OpenGl)

  private val main = Handler(Looper.getMainLooper())

  // Main-thread state.
  private var pacerFps = maximumFps

  override val frameDemands: MlnFfiFrameDemands
    get() =
      MlnFfiFrameDemands.Paced(
        FramePacingOptions(maximumFramesPerSecond = pacerFps?.takeIf { it > 0 }?.toUInt()),
      )

  fun surfaceCreated(surface: Surface, width: Int, height: Int, scaleFactor: Double) {
    onMain { attachSurface(MapExtent.fromPhysical(width, height, scaleFactor)) { surface } }
  }

  fun surfaceChanged(width: Int, height: Int, scaleFactor: Double) {
    onMain {
      // The session resizes its window's surface itself.
      resizeSurface(MapExtent.fromPhysical(width, height, scaleFactor), reallocates = false)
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

  override fun setMaximumFps(maximumFps: Int?) {
    schedule(Duration.ZERO) {
      if (closed || pacerFps == maximumFps) return@schedule
      pacerFps = maximumFps
      // The next frame pass gives the session the new rate.
      requestFrame()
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

  override fun schedule(delay: Duration, action: () -> Unit): ScheduledAction? {
    if (closed) return null
    val runnable = Runnable { action() }
    val posted =
      if (delay > Duration.ZERO) main.postDelayed(runnable, delay.inWholeMillisRoundedUp())
      else main.post(runnable)
    return if (posted) ScheduledAction { main.removeCallbacks(runnable) } else null
  }

  override fun scheduleFrame(delay: Duration, action: () -> Unit): ScheduledAction? {
    checkRenderThread()
    // A paced session's frame passes only take results, so they need not wait for a display frame.
    return schedule(delay, action)
  }

  override fun <T> runAndWait(action: () -> T): T = postToMain(action).get()

  override fun renderTarget(surface: Surface, extent: MapExtent, generation: Long) =
    AndroidSurfaceTarget(surface, backend, extent, generation)

  override fun onTerminalFailure(message: String, error: Throwable, releaseFailure: Throwable?) {
    releaseFailure?.let { logger?.e(it) { "Failed to release the Android map surface" } }
    runCatching { renderer.close() }
      .onFailure { logger?.e(it) { "Failed to close the Android map renderer" } }
    onFailure(IllegalStateException(message, error))
  }

  private fun onMain(action: () -> Unit) {
    if (isRenderThread()) action() else schedule(Duration.ZERO, action)
  }

  /** Like [runAndWait], but drops a queued frame instead of drawing it while the caller waits. */
  private fun <T> tearDownOnMain(action: () -> T): T {
    val teardown = {
      cancelFrame()
      action()
    }
    if (isRenderThread()) return teardown()
    holdFramesForTeardown()
    return postToMain {
      resumeFramesAfterTeardown()
      teardown()
    }
      .get()
  }

  private fun <T> postToMain(action: () -> T): FutureTask<T> =
    FutureTask(action).also { check(main.post(it)) { "The Android main thread is shutting down" } }
}

private fun Duration.inWholeMillisRoundedUp(): Long = (inWholeNanoseconds + 999_999) / 1_000_000
