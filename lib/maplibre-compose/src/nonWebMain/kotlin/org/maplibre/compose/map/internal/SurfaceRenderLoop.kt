@file:OptIn(ExperimentalAtomicApi::class)

package org.maplibre.compose.map.internal

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.nativeffi.FramePacingOptions
import org.maplibre.nativeffi.NativePointer

/**
 * How many times one surface controller rebuilds its render session after a recoverable frame
 * failure, over the controller's whole life. Rendered frames and surface loss do not replenish the
 * count, so a failure that returns after every rebuild stops instead of flickering forever. The
 * Compose-drawn desktop surface is the exception: its hosts rebuild on purpose after each
 * graphics-device change, so it restarts the count once a rebuilt session presents an image.
 */
internal const val MaxRenderRecoveryAttempts = 3

/**
 * Drives native frame demands into a surface that the platform presents itself, such as an Android
 * `Surface` or an Apple `CAMetalLayer`.
 *
 * Subclasses supply the host thread and the render target for their surface type [S]. All render
 * state belongs to the render thread. [requestFrame], [setActive], [setPaused], [setMaximumFps],
 * [withRendererAccess], and [enqueueRenderer] may be called from any thread.
 *
 * The render session demands its own frames, paced to at most [maximumFps]; a frame pass only takes
 * the session's frame results. The session outlives each surface: losing the surface, becoming
 * inactive, or pausing only releases the session's target through [MapRenderer.onTargetLost], and
 * the next surface replaces it. Only closing or a failure ends the session.
 *
 * A failure that is not recoverable, or a recoverable one after [MaxRenderRecoveryAttempts]
 * rebuilds, is terminal: the controller ends the session, reports the failure through
 * [onTerminalFailure], and ignores later surfaces, resizes, and activation changes.
 */
internal abstract class SurfaceRenderLoop<S : Any>(
  protected val renderer: MapRenderer,
  /** Names the platform in log and failure messages. */
  private val platformName: String,
  maximumFps: Int?,
) : MapHostSession {
  /** A queued render-thread action that can be removed before it starts. */
  fun interface ScheduledAction {
    /** Removes the action if it has not started. Safe to call from any thread. */
    fun cancel()
  }

  /** Whether the calling thread is the render thread. */
  protected abstract fun isRenderThread(): Boolean

  /**
   * Queues [action] for the render thread to run later, never inline. Returns null once the thread
   * accepts no more work. Safe to call from any thread.
   */
  protected abstract fun schedule(action: () -> Unit): ScheduledAction?

  /** Runs [action] on the render thread and waits for its result. Not called on that thread. */
  protected abstract fun <T> runAndWait(action: () -> T): T

  /** The render target for a frame into [surface] at [extent]. */
  protected abstract fun renderTarget(
    surface: S,
    extent: MapExtent,
    generation: Long,
  ): MapRenderTarget

  /**
   * Reports a terminal failure. The session has already ended, unless [releaseFailure] says why it
   * could not.
   */
  protected abstract fun onTerminalFailure(
    message: String,
    error: Throwable,
    releaseFailure: Throwable?,
  )

  // Render-thread state.
  protected var surface: S? = null
    private set

  private var extent = MapExtent.Empty
  private var generation = 0L
  private var nextFrameId = 1L
  private var scheduledFrame: ScheduledAction? = null
  /** Teardowns queued from other threads; frames that run before them draw nothing. */
  private val queuedTeardowns = AtomicInt(0)
  private var maximumFps = maximumFps
  private var active = true
  private var paused = false
  private var rendererAttached = false
  /** Set by the subclass once its teardown released the surface. */
  @Volatile protected var closed = false
  private var terminalFailure = false
  private var recoveryAttempts = 0

  /** Whether frames render: the host is active and the platform has not paused rendering. */
  private val rendering: Boolean
    get() = active && !paused

  /** The platform view whose display frame pacing should follow, or null for the main display. */
  protected open fun framePacingView(): NativePointer? = null

  final override val frameDemands: FrameDemands
    get() =
      FrameDemands.Paced(
        FramePacingOptions(
          maximumFramesPerSecond = maximumFps?.takeIf { it > 0 }?.toUInt(),
          view = framePacingView(),
        ),
      )

  /** Caps the session's frame rate; null or a value below 1 removes the cap. */
  fun setMaximumFps(maximumFps: Int?) {
    schedule {
      checkRenderThread()
      if (closed || this.maximumFps == maximumFps) return@schedule
      this.maximumFps = maximumFps
      // The next frame pass gives the session the new rate.
      requestFrameOnRenderThread()
    }
  }

  /** Whether the host shows the map. Takes effect on the render thread after this returns. */
  fun setActive(active: Boolean) {
    schedule { updateRendering { this.active = active } }
  }

  /**
   * Pauses rendering for the platform, independently of [setActive]: frames render only while the
   * host is active and rendering is not paused. Called on the render thread, this takes effect
   * before it returns, so a paused render session has let go of its target and submits no more GPU
   * work; from another thread, it is queued. Ignored once closed or failed.
   */
  fun setPaused(paused: Boolean) {
    if (isRenderThread()) {
      if (!isClosed) updateRendering { this.paused = paused }
    } else {
      schedule { updateRendering { this.paused = paused } }
    }
  }

  /** Applies [change] to the activity flags, then starts or stops rendering to match them. */
  private fun updateRendering(change: () -> Unit) {
    checkRenderThread()
    if (closed || terminalFailure) return
    val wasRendering = rendering
    change()
    if (rendering == wasRendering) return
    cancelFrame()
    try {
      // The session only lets go of its target, and the next frame gives it back.
      if (surface != null) {
        if (rendering) {
          if (!rendererAttached) {
            rendererAttached = true
            renderer.onSurfaceAvailable(this)
          }
        } else if (rendererAttached) {
          renderer.onTargetLost(this)
        }
      }
      if (rendering) requestFrameOnRenderThread()
    } catch (error: Throwable) {
      fail("Failed to change the $platformName map surface activity", error)
    }
  }

  override fun requestFrame() {
    if (isRenderThread()) {
      requestFrameOnRenderThread()
    } else {
      schedule { if (!closed) requestFrameOnRenderThread() }
    }
  }

  override fun <T> withRendererAccess(action: () -> T): T =
    if (isRenderThread()) action() else runAndWait(action)

  override fun enqueueRenderer(action: () -> Unit): Boolean {
    if (isClosed) return false
    if (isRenderThread()) {
      action()
      return true
    }
    return schedule(action) != null
  }

  /** Replaces the current surface with [surface]. Ignored once closed or failed. */
  protected fun attachSurface(extent: MapExtent, surface: S) {
    checkRenderThread()
    if (closed || terminalFailure) return
    try {
      // The session keeps rendering into the previous surface until a frame replaces it.
      this.surface = surface
      this.extent = extent
      generation++
      if (rendering && !rendererAttached) {
        rendererAttached = true
        renderer.onSurfaceAvailable(this)
      }
      renderer.onSurfaceChanged(extent)
      requestFrameOnRenderThread()
    } catch (error: Throwable) {
      rethrowIfFatal(error)
      fail("Failed to create the $platformName map surface", error)
    }
  }

  /**
   * Applies a new [extent] to the current surface. When the surface [reallocates] its buffers on
   * resize, the next frame gets a new target generation. Ignored without a surface or once failed.
   */
  protected fun resizeSurface(extent: MapExtent, reallocates: Boolean) {
    checkRenderThread()
    if (surface == null || closed || terminalFailure || extent == this.extent) return
    this.extent = extent
    if (reallocates) generation++
    try {
      renderer.onSurfaceChanged(extent)
      requestFrameOnRenderThread()
    } catch (error: Throwable) {
      rethrowIfFatal(error)
      fail("Failed to resize the $platformName map surface", error)
    }
  }

  /**
   * Handles the platform taking the surface away: the session only lets go of the surface. After a
   * terminal failure, this works as [detachSurface].
   */
  protected fun loseSurface() {
    checkRenderThread()
    if (terminalFailure) return detachSurface()
    cancelFrame()
    if (surface == null) return
    if (rendererAttached) renderer.onTargetLost(this)
    surface = null
    extent = MapExtent.Empty
  }

  /**
   * Makes the renderer close its session, then drops the surface. Throws when closing fails, and
   * then keeps the surface so a later call can retry.
   */
  protected fun detachSurface() {
    checkRenderThread()
    cancelFrame()
    // The render session names this surface, so it must be closed before the surface is dropped.
    if (rendererAttached) {
      renderer.onSurfaceLost(this)
      rendererAttached = false
    }
    surface = null
    extent = MapExtent.Empty
  }

  /** Drops the queued frame. */
  protected fun cancelFrame() {
    scheduledFrame?.cancel()
    scheduledFrame = null
  }

  /**
   * Stops frames from drawing until the matching [resumeFramesAfterTeardown]. A caller on another
   * thread calls this before it queues a teardown, so the render thread does not draw one more
   * frame before reaching it. Safe to call from any thread.
   */
  protected fun holdFramesForTeardown() {
    val _ = queuedTeardowns.fetchAndAdd(1)
  }

  /** Ends one [holdFramesForTeardown]. Called by the queued teardown on the render thread. */
  protected fun resumeFramesAfterTeardown() {
    val _ = queuedTeardowns.fetchAndAdd(-1)
  }

  protected fun checkRenderThread() {
    check(isRenderThread()) { "$platformName map rendering must run on its render thread" }
  }

  protected fun fail(message: String, error: Throwable) {
    rethrowIfFatal(error)
    terminalFailure = true
    cancelFrame()
    MapLog.e(error) { message }
    val releaseFailure =
      try {
        detachSurface()
        null
      } catch (release: Throwable) {
        rethrowIfFatal(release)
        release
      }
    onTerminalFailure(message, error, releaseFailure)
  }

  private fun requestFrameOnRenderThread() {
    checkRenderThread()
    if (
      closed ||
        terminalFailure ||
        !rendering ||
        surface == null ||
        extent.isEmpty ||
        scheduledFrame != null
    ) {
      return
    }
    scheduledFrame = schedule { renderFrame() }
  }

  private fun renderFrame() {
    scheduledFrame = null
    val currentSurface = surface
    val currentExtent = extent
    if (
      isClosed ||
        closed ||
        terminalFailure ||
        !rendering ||
        currentSurface == null ||
        currentExtent.isEmpty ||
        queuedTeardowns.load() > 0
    ) {
      return
    }

    val frameId = nextFrameId++
    val target = renderTarget(currentSurface, currentExtent, generation)
    val frame = MapFrame(target)

    try {
      when (renderer.render(this, frame)) {
        // The session wakes the host for each frame.
        is FrameResult.Rendered -> Unit

        FrameResult.RetryNextFrame -> requestFrameOnRenderThread()
        FrameResult.AwaitUpdate -> Unit
      }
    } catch (error: Throwable) {
      rethrowIfFatal(error)
      if (error !is RecoverableFrameException || recoveryAttempts >= MaxRenderRecoveryAttempts) {
        fail("$platformName map frame $frameId could not recover", error)
        return
      }
      recoveryAttempts++
      MapLog.w(error) {
        "$platformName map frame $frameId failed; rebuilding the render session " +
          "(attempt $recoveryAttempts of $MaxRenderRecoveryAttempts)"
      }

      // A lost context invalidates the session but not the surface or the map runtime.
      try {
        renderer.onSurfaceLost(this)
        renderer.onSurfaceAvailable(this)
        requestFrameOnRenderThread()
      } catch (error: Throwable) {
        rethrowIfFatal(error)
        fail("Failed to recover the $platformName map render session", error)
      }
    }
  }
}
