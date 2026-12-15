@file:OptIn(ExperimentalAtomicApi::class)

package org.maplibre.compose.map.internal

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.nativeffi.AcquiredFrameHandle
import org.maplibre.nativeffi.FramePacingOptions
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKind
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.RenderCapabilities
import org.maplibre.nativeffi.Wake

/**
 * How many times one surface controller rebuilds its render session after a recoverable frame
 * failure, over the controller's whole life. Rendered frames and surface loss do not replenish the
 * count, so a failure that returns after every rebuild stops instead of flickering forever. The
 * Compose-drawn desktop surface is the exception: its hosts rebuild on purpose after each
 * graphics-device change, so it restarts the count once a rebuilt session presents an image.
 */
internal const val MaxRenderRecoveryAttempts = 3

/**
 * Controls a surface that the native driver presents itself, such as an Android `Surface` or an
 * Apple `CAMetalLayer`.
 *
 * Subclasses supply the host thread and the render target for their surface type [S]. All render
 * state belongs to the render thread. [requestFrame], [setActive], [setMaximumFps],
 * [withRendererAccess], and [enqueueRenderer] may be called from any thread.
 *
 * Surface changes configure native pacing and the target. Native wakes only queue a drain of
 * completed results. Losing a surface or becoming inactive releases the target and keeps the render
 * session until close or failure.
 *
 * A failure that is not recoverable, or a recoverable one after [MaxRenderRecoveryAttempts]
 * rebuilds, is terminal: the controller ends the session, reports the failure through
 * [onTerminalFailure], and ignores later surfaces, resizes, and activation changes.
 */
internal abstract class SurfaceController<S : Any>(
  protected val renderer: MapRenderer,
  /** Names the platform in log and failure messages. */
  private val platformName: String,
  maximumFps: Int?,
) : MapHostSession {
  /** Whether the calling thread is the render thread. */
  protected abstract fun isRenderThread(): Boolean

  /**
   * Queues [action] for the render thread to run later, never inline. Returns false once the thread
   * accepts no more work. Safe to call from any thread.
   */
  protected abstract fun schedule(action: () -> Unit): Boolean

  /** Runs [action] on the render thread and waits for its result. Not called on that thread. */
  protected abstract fun <T> runAndWait(action: () -> T): T

  /** The render target for [surface] at [extent]. */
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
  private val updateQueued = AtomicBoolean(false)
  /** Teardowns queued from other threads; updates ahead of them are skipped. */
  private val queuedTeardowns = AtomicInt(0)
  private var maximumFps = maximumFps
  private var hostActive = true
  private var platformActive = true
  private val active: Boolean
    get() = hostActive && platformActive

  private var rendererAttached = false
  /** Set by the subclass once its teardown released the surface. */
  @Volatile protected var closed = false
  private var terminalFailure = false
  private var recoveryAttempts = 0

  /** The platform view whose display frame pacing should follow, or null for the main display. */
  protected open fun framePacingView(): NativePointer? = null

  /**
   * Validates the attached session's [capabilities] before frames render. Throwing a
   * non-recoverable exception ends the session immediately (for example, to fall back to direct
   * window presentation).
   */
  internal open fun onTargetAttached(capabilities: RenderCapabilities) {}

  /**
   * Receives the newest acquired frame from a natively paced ring target, along with its rendered
   * extent and matching projection. The controller takes ownership of [frame] and must release or
   * discard it.
   */
  internal open fun onAcquiredFrame(
    frame: AcquiredFrameHandle,
    extent: MapExtent,
    projection: MapFrameProjection,
  ) {
    frame.release(GpuSync(GpuSyncKind.CPU_COMPLETE))
  }

  internal val pacing: FramePacingOptions
    get() =
      FramePacingOptions(
        maximumFramesPerSecond = maximumFps?.takeIf { it > 0 }?.toUInt(),
        view = framePacingView(),
      )

  /** Native coalesces wakes until the drain. Never run it inline on the native worker. */
  internal fun frameWake(drain: () -> Unit): Wake {
    val action: () -> Unit = { if (!isClosed && !terminalFailure) withRecovery(drain) }
    return Wake { schedule(action) }
  }

  /** Caps the session's frame rate; null or a value below 1 removes the cap. */
  fun setMaximumFps(maximumFps: Int?) {
    schedule {
      checkRenderThread()
      if (closed || this.maximumFps == maximumFps) return@schedule
      this.maximumFps = maximumFps
      requestFrame()
    }
  }

  fun setActive(active: Boolean) {
    schedule { updateActivity(hostActive = active) }
  }

  /** Applies a host or platform activity change synchronously on the render thread. */
  protected fun updateActivity(
    hostActive: Boolean = this.hostActive,
    platformActive: Boolean = this.platformActive,
  ) {
    checkRenderThread()
    if (closed || terminalFailure) return
    val wasActive = active
    this.hostActive = hostActive
    this.platformActive = platformActive
    if (active == wasActive) return
    try {
      if (surface != null) {
        if (active) {
          if (!rendererAttached) {
            rendererAttached = true
            renderer.onSurfaceAvailable(this)
          }
        } else if (rendererAttached) {
          renderer.onTargetLost(this)
        }
      }
      if (active) requestFrame()
    } catch (error: Throwable) {
      fail("Failed to change the $platformName map surface activity", error)
    }
  }

  /** Map creation, resume and style changes can make a pending surface usable. */
  override fun requestFrame() {
    if (updateQueued.compareAndSet(false, true)) schedule(::updateSurface)
  }

  override fun <T> withRendererAccess(action: () -> T): T =
    if (isRenderThread()) action() else runAndWait(action)

  override fun enqueueRenderer(action: () -> Unit): Boolean {
    if (isClosed) return false
    if (isRenderThread()) {
      action()
      return true
    }
    return schedule(action)
  }

  /** Replaces the current surface with [surface]. Ignored once closed or failed. */
  protected fun attachSurface(extent: MapExtent, surface: S) {
    checkRenderThread()
    if (closed || terminalFailure) return
    try {
      this.surface = surface
      this.extent = extent
      generation++
      if (active && !rendererAttached) {
        rendererAttached = true
        renderer.onSurfaceAvailable(this)
      }
      requestFrame()
    } catch (error: Throwable) {
      rethrowIfFatal(error)
      fail("Failed to create the $platformName map surface", error)
    }
  }

  /** Resizes the existing target in place. */
  protected fun resizeSurface(extent: MapExtent) {
    checkRenderThread()
    if (surface == null || closed || terminalFailure || extent == this.extent) return
    this.extent = extent
    requestFrame()
  }

  /**
   * Handles the platform taking the surface away: the session only lets go of the surface. After a
   * terminal failure, this works as [detachSurface].
   */
  protected fun loseSurface() {
    checkRenderThread()
    if (terminalFailure) return detachSurface()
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
    // The render session names this surface, so it must be closed before the surface is dropped.
    if (rendererAttached) {
      renderer.onSurfaceLost(this)
      rendererAttached = false
    }
    surface = null
    extent = MapExtent.Empty
  }

  /**
   * Stops surface updates until the matching [resumeUpdatesAfterTeardown]. A caller on another
   * thread calls this before it queues a teardown, so the render thread does not attach a target
   * before reaching it. Safe to call from any thread.
   */
  protected fun holdUpdatesForTeardown() {
    val _ = queuedTeardowns.fetchAndAdd(1)
  }

  /** Ends one [holdUpdatesForTeardown]. Called by the queued teardown on the render thread. */
  protected fun resumeUpdatesAfterTeardown() {
    val _ = queuedTeardowns.fetchAndAdd(-1)
  }

  protected fun checkRenderThread() {
    check(isRenderThread()) { "$platformName map rendering must run on its render thread" }
  }

  protected fun fail(message: String, error: Throwable) {
    rethrowIfFatal(error)
    terminalFailure = true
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

  private fun updateSurface() {
    checkRenderThread()
    updateQueued.store(false)
    val currentSurface = surface
    val currentExtent = extent
    if (
      isClosed ||
        terminalFailure ||
        !active ||
        currentSurface == null ||
        currentExtent.isEmpty ||
        queuedTeardowns.load() > 0
    ) {
      return
    }

    withRecovery {
      renderer.updateSurface(this, renderTarget(currentSurface, currentExtent, generation))
    }
  }

  private inline fun withRecovery(action: () -> Unit) {
    try {
      action()
    } catch (error: Throwable) {
      rethrowIfFatal(error)
      if (error !is RecoverableFrameException || recoveryAttempts >= MaxRenderRecoveryAttempts) {
        fail("$platformName map surface could not recover", error)
        return
      }
      recoveryAttempts++
      MapLog.w(error) {
        "$platformName map surface failed; rebuilding the render session " +
          "(attempt $recoveryAttempts of $MaxRenderRecoveryAttempts)"
      }

      // A lost context invalidates the session but not the surface or the map runtime.
      try {
        renderer.onSurfaceLost(this)
        rendererAttached = false
        if (active && surface != null) {
          rendererAttached = true
          renderer.onSurfaceAvailable(this)
          requestFrame()
        }
      } catch (error: Throwable) {
        rethrowIfFatal(error)
        fail("Failed to recover the $platformName map render session", error)
      }
    }
  }
}
