@file:OptIn(ExperimentalAtomicApi::class, ExperimentalCoroutinesApi::class)

package org.maplibre.compose.map

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.maplibre.compose.logging.MapLog
import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.mlnffi.MetalSurfaceTarget
import org.maplibre.compose.mlnffi.MetalTextureTarget
import org.maplibre.compose.mlnffi.MlnFfiFrameDemands
import org.maplibre.compose.mlnffi.MlnFfiFrameResult
import org.maplibre.compose.mlnffi.MlnFfiLock
import org.maplibre.compose.mlnffi.MlnFfiMapFrame
import org.maplibre.compose.mlnffi.MlnFfiMapHostSession
import org.maplibre.compose.mlnffi.MlnFfiRecoverableFrameException
import org.maplibre.compose.mlnffi.MlnFfiRenderTarget
import org.maplibre.compose.mlnffi.MlnFfiSignal
import org.maplibre.compose.mlnffi.OpenGlTextureTarget
import org.maplibre.compose.mlnffi.PlatformWindowTarget
import org.maplibre.compose.mlnffi.currentMlnFfiThreadName
import org.maplibre.compose.mlnffi.firstSlot
import org.maplibre.compose.mlnffi.withLock
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.FrameDemand
import org.maplibre.nativeffi.FrameDemandFlag
import org.maplibre.nativeffi.FramePacingOptions
import org.maplibre.nativeffi.GpuDeviceHandle
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKind
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapView
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.RenderDriverKind
import org.maplibre.nativeffi.RenderFrameResult
import org.maplibre.nativeffi.RenderResult
import org.maplibre.nativeffi.RenderSessionAttachOptions
import org.maplibre.nativeffi.RenderSessionCapabilityFlag
import org.maplibre.nativeffi.RenderSessionHandle
import org.maplibre.nativeffi.Status
import org.maplibre.nativeffi.Wake

/**
 * One host attachment owns its render session and every borrow of its GPU target.
 *
 * The session paces its own frames to the display, or its redraw wake asks the host for a frame
 * pass, which demands one, as [MlnFfiFrameDemands] describes. Acquired frames stay acquired until
 * the host has finished reading them.
 *
 * A host that presents to a [PlatformWindowTarget] or a [MetalSurfaceTarget] can keep its session
 * when its window or layer goes away: [MlnFfiPresentationController.releaseTarget] lets go of it,
 * and the next frame gives the session the host's next one.
 */
internal actual fun createMlnFfiPresentation(
  backend: MapRenderBackend,
  isClosing: () -> Boolean,
  canRender: () -> Boolean,
  getLogger: () -> MapLog?,
  viewport: NativeViewport,
  onAttached: () -> Unit,
): MlnFfiPresentationController =
  NativePresentation(backend, isClosing, canRender, getLogger, viewport, onAttached)

internal class NativePresentation(
  override var backend: MapRenderBackend,
  private val isClosing: () -> Boolean,
  private val canRender: () -> Boolean,
  private val getLogger: () -> MapLog?,
  private val viewport: NativeViewport,
  private val onAttached: () -> Unit,
) : MlnFfiPresentationController {
  private val logger
    get() = getLogger()

  private val stateLock = MlnFfiLock()

  /** A host and every native borrow of its targets retire together on its renderer thread. */
  private inner class RendererAttachment(val host: MlnFfiMapHostSession) {
    /** Renderer-thread state, except that any thread may read a ready [session]. */
    @Volatile var session: RenderSessionHandle? = null
    var driver: RenderDriverKind = RenderDriverKind.CORE_WORKER
    var acquiresFrames = false
    @Volatile var ready = false
    @Volatile var target: MlnFfiRenderTarget? = null
    var demandPending = false
    /** The pacing that the session demands its frames with, when the host paces them. */
    var pacing: FramePacingOptions? = null
    /**
     * The host's GPU objects that [session] renders on, wrapped, or null for a device that the
     * session created. It outlives the session.
     */
    var device: GpuDeviceHandle? = null
    /** The [MlnFfiRenderTarget.deviceKey] of [device]. */
    var deviceKey: Any? = null
    /** Whether the session let go of its window, and waits for the host's next one. */
    var targetReleased = false
    /**
     * Cached `session.getSnapshot().generation` for the current target when known (updated on
     * attach and target replacement; cleared on asynchronous resize or target release).
     */
    var targetGeneration: ULong? = null
    /**
     * Set by the redraw wake, and for each new target, which has nothing on it until a demand. The
     * next frame pass of a host that doesn't pace the session takes it and demands a frame.
     */
    val redrawRequested = AtomicBoolean(false)
    @Volatile var releaseRequested = false
    val released = CompletableDeferred<Result<Unit>>()

    /** Wakes the renderer thread while it waits on the session. */
    val work = MlnFfiSignal()

    /** Set while service of driver work that arrived outside a frame is queued. */
    val serviceQueued = AtomicBoolean(false)

    val callerDriven: Boolean
      get() = driver == RenderDriverKind.CALLER_GRAPHICS_THREAD

    fun attachOptions(driver: RenderDriverKind, demands: MlnFfiFrameDemands) =
      RenderSessionAttachOptions(
        driver = driver,
        frameWake =
          Wake {
            work.signal()
            if (!releaseRequested) host.requestFrame()
          },
        // A paced session can't have a redraw wake.
        redrawWake =
          if (demands is MlnFfiFrameDemands.Paced) Wake()
          else
            Wake {
              redrawRequested.store(true)
              if (!releaseRequested) host.requestFrame()
            },
        driverWorkWake =
          if (driver != RenderDriverKind.CALLER_GRAPHICS_THREAD) Wake()
          else
            Wake {
              work.signal()
              if (serviceQueued.compareAndSet(false, true)) {
                try {
                  if (
                    !host.enqueueRenderer {
                      serviceQueued.store(false)
                      service()
                    }
                  )
                    serviceQueued.store(false)
                } catch (error: Exception) {
                  serviceQueued.store(false)
                  logger?.d(error) { "Could not queue render session driver work" }
                }
              }
            },
      )

    /**
     * Renderer thread. Runs the session's queued driver work when the renderer thread drives it.
     */
    fun service() {
      val current = session ?: return
      if (!callerDriven) return
      try {
        (target?.firstSlot as? OpenGlTextureTarget)?.makeContextCurrent?.invoke()
        current.serviceDriverWork()
      } catch (error: MaplibreException) {
        // A session closing on this thread has nothing left to service.
        logger?.d(error) { "Render session driver service failed" }
      }
    }

    /**
     * Renderer thread. Waits for [work], driving the session meanwhile when it needs this thread. A
     * released session still needs its driver work serviced until the release completes.
     */
    fun <T> await(session: RenderSessionHandle, completion: Completion<T>): T {
      val work = completion.asDeferred()
      work.invokeOnCompletion { this.work.signal() }
      while (!work.isCompleted) {
        if (callerDriven) {
          (target?.firstSlot as? OpenGlTextureTarget)?.makeContextCurrent?.invoke()
          try {
            session.serviceDriverWork()
          } catch (error: MaplibreException) {
            // A release that finished meanwhile no longer takes service; its completion follows.
            if (error.status != Status.INVALID_STATE) throw error
          }
        }
        if (work.isCompleted) break
        this.work.await()
      }
      work.getCompletionExceptionOrNull()?.let { throw it }
      return work.getCompleted()
    }

    /**
     * Renderer thread. Finishes driver work before releasing the host's graphics objects. The
     * release detaches an attached session first, and abandons one that failed or was abandoned.
     */
    fun closeSession() {
      val closing = session ?: return
      session = null
      ready = false
      demandPending = false
      pacing = null
      targetReleased = false
      redrawRequested.store(false)
      try {
        await(closing, closing.release())
      } finally {
        target = null
        // Released only once the session no longer renders on it.
        device?.close()
        device = null
        deviceKey = null
      }
    }

    /**
     * Renderer thread. Lets the session go of its target and keeps the session, its renderer, and
     * its tiles for the host's next target. The host may destroy the target once this returns, so
     * it waits until the session has stopped using it. That holds for a Metal layer, and for an
     * Android window too: the session keeps its own reference to the window, but `SurfaceView`
     * destroys the window's surface once `surfaceDestroyed` returns, and Android 8.0 crashes if the
     * session still draws into it then. A session that can't let go of its target is released
     * whole, and the next target attaches a new one.
     */
    fun releaseTarget() {
      val current = session ?: return
      if (targetReleased || releaseRequested) return
      targetReleased = true
      targetGeneration = null
      ready = false
      releaseCount++
      try {
        await(current, current.releaseTarget())
      } catch (error: MaplibreException) {
        logger?.d(error) { "The render session could not release its target; releasing it" }
        closeSession()
      }
    }

    fun release(): Result<Unit> {
      if (released.isCompleted) return released.getCompleted()
      releaseRequested = true
      return runCatching { closeSession() }.also { released.complete(it) }
    }

    private fun requestRelease() {
      if (released.isCompleted) return
      releaseRequested = true
      try {
        host.completeConsumerAccess()
      } finally {
        // Rejection means the host is shutting down. Its onSurfaceLost still owns this release.
        host.enqueueRenderer { release() }
      }
    }

    suspend fun releaseAndAwait() {
      requestRelease()
      released.await().getOrThrow()
    }

    /** Host handoff runs on the incoming host's renderer thread, never on the outgoing one. */
    fun releaseBeforeHandoff() {
      requestRelease()
      if (!released.isCompleted) {
        val done = MlnFfiSignal()
        released.invokeOnCompletion { done.signal() }
        while (!released.isCompleted) done.await()
      }
      released.getCompleted().getOrThrow()
    }
  }

  @Volatile private var rendererAttachment: RendererAttachment? = null

  /** Renderer-thread state, read by tests. */
  @Volatile
  override var attachCount: Int = 0
    private set

  @Volatile
  override var retargetCount: Int = 0
    private set

  @Volatile
  override var resizeCount: Int = 0
    private set

  @Volatile
  internal var releaseCount: Int = 0
    private set

  /** Renderer-thread state, read by tests. */
  @Volatile
  override var hasRenderedAFrame: Boolean = false
    private set

  override fun onSurfaceAvailable(session: MlnFfiMapHostSession) {
    while (!isClosing() && !session.isClosed) {
      val previous = stateLock.withLock { rendererAttachment }
      previous?.releaseBeforeHandoff()
      val published = stateLock.withLock {
        if (rendererAttachment !== previous) false
        else {
          if (isClosing() || session.isClosed) return
          rendererAttachment = RendererAttachment(session)
          true
        }
      }
      if (published) {
        requestRender()
        return
      }
    }
  }

  override fun onSurfaceLost(session: MlnFfiMapHostSession) {
    // The render session must go before the host session is dropped: that is the only route to the
    // thread allowed to drive the session's teardown.
    logger?.i { "Host surface lost; closing the render session and waiting for a new one" }
    val attachment = stateLock.withLock {
      val current = rendererAttachment?.takeIf { it.host === session } ?: return
      current
    }
    try {
      attachment.host.completeConsumerAccess()
    } finally {
      try {
        attachment.host.withRendererAccess { attachment.release().getOrThrow() }
      } finally {
        stateLock.withLock { if (rendererAttachment === attachment) rendererAttachment = null }
      }
    }
  }

  /**
   * The host [session] lost its target but stays. Its render session waits for the next target.
   * Once this returns, the host may destroy the old target.
   */
  override fun releaseTarget(session: MlnFfiMapHostSession) {
    val attachment =
      stateLock.withLock { rendererAttachment?.takeIf { it.host === session } } ?: return
    try {
      // A session releases its target only after every acquired frame.
      attachment.host.completeConsumerAccess()
    } finally {
      attachment.host.withRendererAccess { attachment.releaseTarget() }
    }
  }

  override suspend fun resume() {
    val attachment = rendererAttachment
    if (attachment?.releaseRequested == true) {
      attachment.released.await().getOrThrow()
      attachment.host.enqueueRenderer {
        stateLock.withLock {
          if (rendererAttachment === attachment && !isClosing() && !attachment.host.isClosed) {
            rendererAttachment = RendererAttachment(attachment.host)
          }
        }
        requestRender()
      }
    } else requestRender()
  }

  override suspend fun release(keepHost: Boolean) {
    val attachment = rendererAttachment
    if (attachment == null) return
    attachment.releaseAndAwait()
    if (!keepHost)
      stateLock.withLock {
        if (rendererAttachment === attachment) rendererAttachment = null
      }
  }

  /** Host and extent changes schedule work on either kind of target. */
  override fun requestRender() {
    val attachment = rendererAttachment ?: return
    attachment.host.requestFrame()
  }

  /** The attached render session, once it has drawn a frame, for queries from any thread. */
  /** The host session presented into, if any. */
  override val host: MlnFfiMapHostSession?
    get() = rendererAttachment?.host

  override fun readySession(): RenderSessionHandle? {
    val attachment = rendererAttachment ?: return null
    if (isClosing() || attachment.releaseRequested || !attachment.ready) return null
    return attachment.session
  }

  override fun render(
    host: MlnFfiMapHostSession,
    map: MapHandle,
    frame: MlnFfiMapFrame,
    captureProjection: Boolean,
  ): MlnFfiFrameResult {
    val attachment =
      rendererAttachment?.takeIf { it.host === host } ?: return MlnFfiFrameResult.AwaitUpdate
    if (frame.target.extent.isEmpty) return MlnFfiFrameResult.AwaitUpdate

    viewport.captureRenderPadding()
    if (!ensureAttached(attachment, map, frame)) return MlnFfiFrameResult.AwaitUpdate
    val session = attachment.session ?: return MlnFfiFrameResult.AwaitUpdate
    val demands = host.frameDemands
    if (demands is MlnFfiFrameDemands.Paced) {
      return takePacedFrames(attachment, map, session, demands, frame, captureProjection)
    }
    val completed =
      try {
        val results = session.drainFrameResults()
        val completed =
          results.firstOrNull { it.disposition == RenderResult.FAILED }
            ?: results.lastOrNull { it.disposition == RenderResult.RENDERED }
            ?: results.lastOrNull()
        if (completed != null) attachment.demandPending = false
        completed
      } catch (error: MaplibreException) {
        // A failed session rejects new demands with its failure status.
        throw sessionFailed(session, error)
      }
    val outcome =
      if (completed == null) MlnFfiFrameResult.AwaitUpdate
      else presentResult(attachment, map, session, frame, completed, captureProjection)
    // After the acquisition, so that a single borrowed texture keeps the completed frame until the
    // host holds it.
    demandAfterRedraw(attachment, session)
    return outcome
  }

  /**
   * Demands a frame once the session has asked for a redraw. One demand at a time keeps rendering
   * at the pace of the host's frame passes.
   */
  private fun demandAfterRedraw(attachment: RendererAttachment, session: RenderSessionHandle) {
    if (attachment.demandPending || !attachment.redrawRequested.exchange(false)) return
    attachment.demandPending = true
    try {
      session.demandFrame(FrameDemand())
    } catch (error: MaplibreException) {
      throw sessionFailed(session, error)
    }
  }

  private fun presentResult(
    attachment: RendererAttachment,
    map: MapHandle,
    session: RenderSessionHandle,
    frame: MlnFfiMapFrame,
    result: RenderFrameResult,
    captureProjection: Boolean,
  ): MlnFfiFrameResult {
    when (result.disposition) {
      RenderResult.RENDERED -> {
        // Replacement retires unacquired textures; a queued result can still describe the old one.
        val expected = attachment.targetGeneration ?: session.getSnapshot().generation
        if (result.generation != expected) return retry(attachment)
      }
      RenderResult.FAILED -> throw sessionFailed(session, null)
      // The map had nothing new to draw, or a later demand took this one's place.
      RenderResult.NO_UPDATE,
      RenderResult.SUPERSEDED -> return MlnFfiFrameResult.AwaitUpdate
      else -> return retry(attachment)
    }
    var presentedView = result.view
    try {
      if (attachment.acquiresFrames) {
        val acquired = session.acquireFrame() ?: return retry(attachment)
        try {
          presentedView = acquired.getResult().view
          frame.slot = acquired.textureSlot(frame.target)
          acquired.withProducerSync { sync ->
            check(sync.kind == GpuSyncKind.CPU_COMPLETE) {
              "The host draws only frames whose producer work is complete, not ${sync.kind}"
            }
          }
        } catch (error: Throwable) {
          acquired.release(GpuSync(GpuSyncKind.CPU_COMPLETE))
          throw error
        }
        frame.releaseAfterReads = { consumerCompleted ->
          if (!consumerCompleted)
            attachment.host.withRendererAccess {
              if (attachment.session === session) session.abandon()
            }
          // The host's reads have finished on the CPU timeline by now.
          acquired.release(GpuSync(GpuSyncKind.CPU_COMPLETE))
        }
        // The next pass lets the host release this frame once it has drawn it. A ring whose every
        // texture holds an acquired frame renders nothing more until then.
        attachment.host.requestFrame()
      }
    } catch (error: MaplibreException) {
      throw MlnFfiRecoverableFrameException("The MapLibre render session failed", error)
    }
    return presented(attachment, map, frame, presentedView, captureProjection)
  }

  /** Renderer thread. Takes the frames that the session's pacing demanded. */
  private fun takePacedFrames(
    attachment: RendererAttachment,
    map: MapHandle,
    session: RenderSessionHandle,
    demands: MlnFfiFrameDemands.Paced,
    frame: MlnFfiMapFrame,
    captureProjection: Boolean,
  ): MlnFfiFrameResult {
    val rendered =
      try {
        if (attachment.pacing != demands.options) {
          session.setFramePacing(demands.options)
          attachment.pacing = demands.options
        }
        val results = session.drainFrameResults()
        if (results.any { it.disposition == RenderResult.FAILED })
          throw sessionFailed(session, null)
        val latest =
          results.lastOrNull { it.disposition == RenderResult.RENDERED }
            ?: return MlnFfiFrameResult.AwaitUpdate
        // A frame from before the session's last retarget showed the previous window.
        val expected = attachment.targetGeneration ?: session.getSnapshot().generation
        if (latest.generation != expected) return MlnFfiFrameResult.AwaitUpdate
        latest
      } catch (error: MaplibreException) {
        throw sessionFailed(session, error)
      }
    return presented(attachment, map, frame, rendered.view, captureProjection)
  }

  /** A frame to ask for again, which this pass demands. */
  private fun retry(attachment: RendererAttachment): MlnFfiFrameResult {
    attachment.redrawRequested.store(true)
    return MlnFfiFrameResult.AwaitUpdate
  }

  private fun presented(
    attachment: RendererAttachment,
    map: MapHandle,
    frame: MlnFfiMapFrame,
    presentedView: MapView,
    captureProjection: Boolean,
  ): MlnFfiFrameResult {
    attachment.ready = true

    if (!hasRenderedAFrame) {
      hasRenderedAFrame = true
      logger?.i {
        "Rendered the first map frame with $backend on ${currentMlnFfiThreadName()}, " +
          "extent ${frame.target.extent}"
      }
    }
    return MlnFfiFrameResult.Rendered(
      if (captureProjection)
        viewport.captureFrameProjection(map, presentedView, frame.target.extent)
      else null,
    )
  }

  /**
   * Renderer thread only. Re-reads the lifecycle: teardown marks the session closing before it
   * queues its release on this thread, and a session attached behind that release is never closed.
   */
  private fun ensureAttached(
    attachment: RendererAttachment,
    map: MapHandle,
    frame: MlnFfiMapFrame,
  ): Boolean {
    val extent = frame.target.extent
    if (!canRender() || attachment.releaseRequested) return false
    val attached = attachment.target
    val live = attachment.session
    val sameTarget =
      live != null && !attachment.targetReleased && attached?.generation == frame.target.generation
    if (sameTarget && attached.extent == extent) return true

    attachment.ready = false
    if (
      sameTarget &&
        attached.extent.scaleFactor == extent.scaleFactor &&
        frame.target is MetalSurfaceTarget
    ) {
      // A Metal session resizes its layer itself, keeping the same layer.
      try {
        live.discarding.resize(extent.toLogicalExtent())
      } catch (error: MaplibreException) {
        throw sessionFailed(live, error)
      }
      attachment.targetGeneration = null
      resizeCount++
      attachment.target = frame.target
      onAttached()
      return true
    }
    // A renderer compiles its shaders for one pixel ratio, so a scale-factor change needs a new
    // one.
    val retargeted =
      live != null &&
        attached != null &&
        attached.extent.scaleFactor == extent.scaleFactor &&
        retarget(
          attachment,
          live,
          previous = attached.takeUnless { attachment.targetReleased },
          target = frame.target,
          extent = extent,
        )
    if (retargeted) {
      retargetCount++
    } else {
      // A map permits one render session; release it before borrowing the replacement target.
      attachment.closeSession()
      try {
        attach(attachment, map, frame.target, extent)
      } catch (error: Throwable) {
        logger?.e(error) { "Failed to attach a render session to the host target" }
        throw error
      }
      attachCount++
    }
    attachment.target = frame.target
    attachment.redrawRequested.store(true)
    onAttached()
    return true
  }

  private fun driverFor(target: MlnFfiRenderTarget): RenderDriverKind =
    when (target.firstSlot) {
      // Metal queues are thread-safe, so the session renders on its own worker.
      is MetalTextureTarget,
      is MetalSurfaceTarget -> RenderDriverKind.CORE_WORKER
      // The session renders with the graphics context that it creates for the window.
      is PlatformWindowTarget -> RenderDriverKind.CORE_WORKER
      // OpenGL requires the thread whose context the host made current. A Vulkan session shares
      // its queue with the host's own submissions on this thread.
      else -> RenderDriverKind.CALLER_GRAPHICS_THREAD
    }

  private fun attach(
    attachment: RendererAttachment,
    map: MapHandle,
    target: MlnFfiRenderTarget,
    extent: MapExtent,
  ) {
    val driver = driverFor(target)
    attachment.target = target
    val demands = attachment.host.frameDemands
    val options = attachment.attachOptions(driver, demands)
    (target.firstSlot as? OpenGlTextureTarget)?.makeContextCurrent?.invoke()
    val device = wrapTargetDevice(target)
    val started: RenderSessionHandle =
      try {
        map.attachTarget(target, extent, device, options)
      } catch (error: Throwable) {
        device?.close()
        throw error
      }
    attachment.device = device
    attachment.deviceKey = target.deviceKey
    attachment.session = started
    attachment.driver = driver
    attachment.target = target
    try {
      if (demands is MlnFfiFrameDemands.Paced) {
        started.setFramePacing(demands.options)
        attachment.pacing = demands.options
      }
      attachment.await(started, started.ready)
      attachment.targetGeneration = started.getSnapshot().generation
      attachment.acquiresFrames =
        RenderSessionCapabilityFlag.FRAME_ACQUISITION in started.getCapabilities().flags
    } catch (error: Throwable) {
      // A failed attachment still needs detach or abandon before the session can retire.
      runCatching { attachment.closeSession() }.exceptionOrNull()?.let(error::addSuppressed)
      throw error
    }
  }

  /**
   * Whether [session] took the replacement; a refusal leaves it rendering into its old target.
   * [previous] is the target that the session renders into, or null after [releaseTarget].
   */
  private fun retarget(
    attachment: RendererAttachment,
    session: RenderSessionHandle,
    previous: MlnFfiRenderTarget?,
    target: MlnFfiRenderTarget,
    extent: MapExtent,
  ): Boolean {
    // A session renders on the device it attached with.
    if (target.deviceKey != attachment.deviceKey) return false
    try {
      val replacement: Completion<*>? =
        when (target) {
          is PlatformWindowTarget ->
            if (previous is PlatformWindowTarget && previous.window === target.window) {
              // The session resizes its window's surface and the map in order with its frames.
              session.discarding.resize(extent.toLogicalExtent())
              // The resized window has no image yet, but a Vulkan session has nothing new to draw
              // until the map changes, so paced frames would leave the window black.
              session.demandFrame(FrameDemand(flags = FrameDemandFlag.FORCE))
              null
            } else session.replaceTarget(target, extent)
          else -> {
            (target.firstSlot as? OpenGlTextureTarget)?.makeContextCurrent?.invoke()
            session.replaceTarget(target, extent)
          }
        }
      replacement?.let { attachment.await(session, it) }
      attachment.targetGeneration =
        if (replacement != null) session.getSnapshot().generation else null
      attachment.targetReleased = false
    } catch (error: MaplibreException) {
      // A replacement belonging to another device or in another pixel format.
      if (error.status != Status.INVALID_ARGUMENT && error.status != Status.UNSUPPORTED) throw error
      return refusedTarget(error)
    }
    return true
  }

  private fun refusedTarget(error: MaplibreException): Boolean {
    logger?.d(error) {
      "The render session would not take the host's replacement target; re-attaching instead"
    }
    return false
  }

  /**
   * Why [session] failed, for the host's recovery. A session that failed for any reason accepts
   * nothing but its release, so recovery attaches a new one, which the host bounds in attempts.
   */
  private fun sessionFailed(
    session: RenderSessionHandle,
    cause: MaplibreException?,
  ): MlnFfiRecoverableFrameException {
    val status = runCatching { session.getSnapshot().failureStatus }.getOrNull()
    val reason = runCatching { session.getFailure() }.getOrNull()?.takeIf { it.isNotBlank() }
    return MlnFfiRecoverableFrameException(
      "The MapLibre render session failed (${status ?: cause?.status}): " +
        (reason ?: cause?.message ?: "no reason given"),
      cause,
    )
  }
}
