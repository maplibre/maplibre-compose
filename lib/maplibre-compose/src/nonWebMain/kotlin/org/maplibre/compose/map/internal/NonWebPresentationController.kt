@file:OptIn(ExperimentalAtomicApi::class, ExperimentalCoroutinesApi::class)

package org.maplibre.compose.map.internal

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.extent
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.FrameDemand
import org.maplibre.nativeffi.FrameDemandFlag
import org.maplibre.nativeffi.FramePacingOptions
import org.maplibre.nativeffi.GpuDeviceHandle
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKind
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.RenderAttachOptions
import org.maplibre.nativeffi.RenderCapabilityFlag
import org.maplibre.nativeffi.RenderDriverKind
import org.maplibre.nativeffi.RenderFrameResult
import org.maplibre.nativeffi.RenderResult
import org.maplibre.nativeffi.Status
import org.maplibre.nativeffi.Wake

/**
 * One host attachment owns its render session and every borrow of its GPU target.
 *
 * A direct surface uses native pacing and drains results on its renderer thread. For textures, the
 * redraw wake asks the host to demand a frame. Acquired frames stay acquired until the host has
 * finished reading them.
 *
 * A host that presents to a [PlatformWindowTarget] or a [MetalSurfaceTarget] can keep its session
 * when its window or layer goes away: [MapPresentationController.releaseTarget] lets go of it, and
 * the next surface update gives the session the host's next one.
 */
internal actual fun createPresentationController(
  isClosing: () -> Boolean,
  canRender: () -> Boolean,
  viewport: MapViewport,
  onAttached: () -> Unit,
): MapPresentationController =
  NonWebPresentationController(isClosing, canRender, viewport, onAttached)

internal class NonWebPresentationController(
  isClosing: () -> Boolean,
  canRender: () -> Boolean,
  viewport: MapViewport,
  onAttached: () -> Unit,
) : MapPresentationController(isClosing, canRender, viewport, onAttached) {
  private val stateLock = reentrantLock()

  /** A host and every native borrow of its targets retire together on its renderer thread. */
  private inner class RendererAttachment(val host: MapHostSession) {
    /** Renderer-thread state, except that any thread may check [isReady]. */
    @Volatile var map: MapHandle? = null
    /**
     * Monotonic per target attachment so stale frame release callbacks cannot abandon a reattach.
     */
    var attachToken: Long = 0L
    var driver: RenderDriverKind = RenderDriverKind.CORE_WORKER
    var acquiresFrames = false
    var readsBack = false
    @Volatile var ready = false
    @Volatile var target: MapRenderTarget? = null
    var demandPending = false
    /** Last options given to the native frame pacer, if any. */
    var pacing: FramePacingOptions? = null
    /** Held across target replacements, or null when the session owns its device. */
    var device: DeviceLease<GpuDeviceHandle>? = null
    /** The [MapRenderTarget.deviceKey] of [device]. */
    var deviceKey: Any? = null
    /** Whether the map let go of its window, and waits for the host's next one. */
    var targetReleased = false
    /**
     * Set by the redraw wake, and for each new target, which has nothing on it until a demand. The
     * next frame pass of a host that doesn't pace the map takes it and demands a frame.
     */
    val redrawRequested = AtomicBoolean(false)
    @Volatile var releaseRequested = false
    val released = CompletableDeferred<Result<Unit>>()

    /** Wakes the renderer thread while it waits on the target. */
    val work = ThreadSignal()

    /** Set while service of driver work that arrived outside a frame is queued. */
    val serviceQueued = AtomicBoolean(false)

    val callerDriven: Boolean
      get() = driver == RenderDriverKind.CALLER_GRAPHICS_THREAD

    private val surface = host as? SurfaceController<*>

    fun attachOptions(driver: RenderDriverKind) =
      RenderAttachOptions(
        driver = driver,
        producerSyncKinds = host.producerSyncKinds,
        frameWake =
          surface?.frameWake { drainSurfaceResults() }
            ?: Wake {
              work.signal()
              if (!releaseRequested) host.frameReady()
            },
        // A paced target can't have a redraw wake.
        redrawWake =
          if (surface != null) Wake()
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
                  MapLog.d(error) { "Could not queue render target driver work" }
                }
              }
            },
      )

    /** A wake is armed again only by a drain, even if the surface was released meanwhile. */
    private fun drainSurfaceResults() {
      val current = map ?: return
      if (releaseRequested) return
      try {
        val results = current.drainFrameResults()
        if (results.any { it.disposition == RenderResult.FAILED })
          throw sessionFailed(current, null)
        if (targetReleased) return
        if (acquiresFrames) {
          val acquired = current.acquireFrame() ?: return
          try {
            val result = acquired.getResult()
            if (!rendersCurrentTarget(current, result)) {
              acquired.release(GpuSync(GpuSyncKind.CPU_COMPLETE))
              return
            }
            val info = acquired.getInfo()
            val renderedExtent =
              MapExtent.fromPhysical(info.width.toInt(), info.height.toInt(), info.scaleFactor)
            val projection =
              viewport.captureFrameProjection(
                map = current,
                view = result.view,
                extent = renderedExtent,
                globeRendering = result.frameTransform.globe,
              )
            ready = true
            recordFirstFrame(renderedExtent)
            checkNotNull(surface).onAcquiredFrame(acquired, renderedExtent, projection)
          } catch (error: Throwable) {
            if (!acquired.isClosed) {
              runCatching { acquired.release(GpuSync(GpuSyncKind.CPU_COMPLETE)) }
                .exceptionOrNull()
                ?.let(error::addSuppressed)
            }
            throw error
          }
          return
        }
        if (ready) return
        val latest = results.lastOrNull { it.disposition == RenderResult.RENDERED } ?: return
        // A queued result can belong to the window before a resize or replacement.
        if (!rendersCurrentTarget(current, latest)) return
        ready = true
        recordFirstFrame(checkNotNull(target).extent)
      } catch (error: MaplibreException) {
        throw sessionFailed(current, error)
      }
    }

    fun updatePacing(map: MapHandle) {
      val options = surface?.pacing ?: return
      if (options == pacing) return
      try {
        map.setFramePacing(options)
      } catch (error: MaplibreException) {
        throw sessionFailed(map, error)
      }
      pacing = options
      lastPacing = options
    }

    /** Renderer thread. Runs the map's queued driver work when the renderer thread drives it. */
    fun service() {
      val current = map ?: return
      if (!callerDriven || releaseRequested) return
      try {
        (target?.firstSlot as? OpenGlTextureTarget)?.makeContextCurrent?.invoke()
        current.serviceDriverWork()
      } catch (error: MaplibreException) {
        // A target closing on this thread has nothing left to service.
        MapLog.d(error) { "Render target driver service failed" }
      }
    }

    /**
     * Renderer thread. Waits for [completion], driving [map] meanwhile when it needs this thread. A
     * detaching target still needs its driver work serviced until the detach completes.
     */
    fun <T> await(map: MapHandle, completion: Completion<T>): T {
      val work = completion.asDeferred()
      work.invokeOnCompletion { this.work.signal() }
      while (!work.isCompleted) {
        if (callerDriven) {
          (target?.firstSlot as? OpenGlTextureTarget)?.makeContextCurrent?.invoke()
          try {
            map.serviceDriverWork()
          } catch (error: MaplibreException) {
            // A detach that finished meanwhile no longer takes service; its completion follows.
            if (error.status != Status.INVALID_STATE) throw error
          }
        }
        if (work.isCompleted) break
        this.work.await()
      }
      work.getCompletionExceptionOrNull()?.let { throw it }
      return work.getCompleted()
    }

    /** Renderer thread. Finishes driver work before releasing the host's graphics objects. */
    fun closeSession(lost: Boolean = false) {
      val closing = map ?: return
      attachToken++
      map = null
      ready = false
      demandPending = false
      pacing = null
      targetReleased = false
      redrawRequested.store(false)
      // The session may have failed before the host drained its last frame.
      var deviceLost = lost
      if (target?.backend == MapRenderBackend.Vulkan && !deviceLost) {
        deviceLost =
          runCatching { closing.getRenderSnapshot().failureStatus }.getOrNull() ==
            Status.TARGET_LOST
      }
      try {
        // Release any frame acquired on this renderer thread before detaching the target.
        surface?.completeConsumerAccess()
        await(closing, closing.detachTarget())
      } catch (error: MaplibreException) {
        if (error.isTargetLost) deviceLost = true
        else if (error.status != Status.INVALID_STATE) throw error
      } finally {
        target = null
        // Released only once the map no longer renders on it.
        device?.release(deviceLost)
        device = null
        deviceKey = null
      }
    }

    /**
     * Renderer thread. Lets the map go of its target and keeps its renderer and tiles for the
     * host's next target. The host may destroy the target once this returns, so it waits until the
     * map has stopped using it.
     */
    fun releaseTarget() {
      val current = map ?: return
      if (targetReleased || releaseRequested) return
      targetReleased = true
      if (pacing?.view != null) pacing = null
      ready = false
      releaseCount++
      try {
        // Release any frame acquired on this renderer thread before releasing the target ring.
        surface?.completeConsumerAccess()
        await(current, current.releaseTarget())
      } catch (error: MaplibreException) {
        MapLog.d(error) { "The map could not release its target; detaching it" }
        closeSession(lost = error.isTargetLost)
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
        val done = ThreadSignal()
        released.invokeOnCompletion { done.signal() }
        while (!released.isCompleted) done.await()
      }
      released.getCompleted().getOrThrow()
    }
  }

  @Volatile private var rendererAttachment: RendererAttachment? = null

  override val backend: MapRenderBackend?
    get() = rendererAttachment?.target?.backend

  internal val deviceForTest: GpuDeviceHandle?
    get() = rendererAttachment?.device?.handle

  /** Renderer-thread state, read by tests. */
  @Volatile
  internal var releaseCount: Int = 0
    private set

  @Volatile
  internal var lastPacing: FramePacingOptions? = null
    private set

  private val memoryReductions = AtomicInt(0)

  /** How many times a render session reduced its memory use, read by tests. */
  internal val memoryReductionCount: Int
    get() = memoryReductions.load()

  override val sessionFailureMessage: String
    get() = "The MapLibre render session failed"

  override fun describeRenderer(): String {
    val thread = currentThreadName()
    return if (thread.isNotEmpty()) "$backend on $thread" else "$backend"
  }

  override fun onSurfaceAvailable(session: MapHostSession) {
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

  override fun onSurfaceLost(session: MapHostSession) {
    // The render session must go before the host session is dropped: that is the only route to the
    // thread allowed to drive the session's teardown.
    MapLog.i { "Host surface lost; closing the render session and waiting for a new one" }
    val attachment =
      stateLock.withLock { rendererAttachment?.takeIf { it.host === session } } ?: return
    attachment.releaseRequested = true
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
  override fun releaseTarget(session: MapHostSession) {
    val attachment =
      stateLock.withLock { rendererAttachment?.takeIf { it.host === session } } ?: return
    try {
      // A session releases its target only after every acquired frame.
      attachment.host.completeConsumerAccess()
    } finally {
      attachment.host.withRendererAccess { attachment.releaseTarget() }
    }
  }

  override fun reduceMemoryUse(session: MapHostSession) {
    if (isClosing() || session.isClosed) return
    val attachment = rendererAttachment ?: return
    if (attachment.host !== session || attachment.releaseRequested) return
    // Releasing the surface leaves the renderer attached, even though it isn't ready to draw.
    val map = attachment.map ?: return
    try {
      map.reduceMemoryUse().asDeferred().invokeOnCompletion { error ->
        if (error == null) {
          val _ = memoryReductions.fetchAndAdd(1)
        } else {
          MapLog.d(error) { "The map could not reduce its memory use" }
        }
      }
    } catch (error: MaplibreException) {
      // A failed renderer refuses the request. Frame handling reports the failure.
      MapLog.d(error) { "The map could not reduce its memory use" }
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
  override fun requestRender(force: Boolean) {
    val attachment = rendererAttachment ?: return
    attachment.host.requestFrame()
  }

  /** The host session presented into, if any. */
  override val host: MapHostSession?
    get() = rendererAttachment?.host

  override val isReady: Boolean
    get() {
      val attachment = rendererAttachment ?: return false
      return !isClosing() &&
        !attachment.releaseRequested &&
        attachment.ready &&
        attachment.map != null
    }

  override fun updateSurface(host: MapHostSession, map: MapHandle, target: MapRenderTarget) {
    val attachment = rendererAttachment?.takeIf { it.host === host } ?: return
    if (ensureAttached(attachment, map, target)) attachment.updatePacing(map)
  }

  override fun render(
    host: MapHostSession,
    map: MapHandle,
    frame: MapFrame,
    captureProjection: Boolean,
  ): FrameResult {
    val attachment =
      rendererAttachment?.takeIf { it.host === host } ?: return FrameResult.AwaitUpdate
    if (frame.target.extent.isEmpty) return FrameResult.AwaitUpdate

    viewport.captureRenderAnchor()
    // Resizing an exported ring retires its unacquired textures. Take the completed image
    // at its original extent before requesting the next size on the same ring.
    val requested = frame.target
    val current = attachment.target
    val resizing =
      current is ExportedRingTarget &&
        requested is ExportedRingTarget &&
        !attachment.targetReleased &&
        current.generation == requested.generation &&
        current.extent != requested.extent
    if (resizing) frame.target = current
    if (!ensureAttached(attachment, map, frame.target)) return FrameResult.AwaitUpdate
    val attachedMap = attachment.map ?: return FrameResult.AwaitUpdate
    val completed = drainCompletedFrame(attachedMap) { attachment.demandPending = false }
    val outcome =
      if (completed == null) FrameResult.AwaitUpdate
      else presentResult(attachment, attachedMap, frame, completed, captureProjection)
    if (resizing && !ensureAttached(attachment, map, requested)) return outcome
    // After the acquisition, so that a single borrowed texture keeps the completed frame until the
    // host holds it.
    demandAfterRedraw(attachment, attachedMap, frame)
    return outcome
  }

  /**
   * Demands a frame once the map has asked for a redraw. One demand at a time keeps rendering at
   * the pace of the host's frame passes.
   */
  private fun demandAfterRedraw(attachment: RendererAttachment, map: MapHandle, frame: MapFrame) {
    if (attachment.demandPending) return
    if (!frame.allowRender) {
      // Collecting the last image consumed the host wake. Keep this redraw for the next slot.
      if (attachment.redrawRequested.load()) attachment.host.requestFrame()
      return
    }
    if (!attachment.redrawRequested.exchange(false)) return
    frame.renderRequested = true
    attachment.demandPending = true
    demandFrame(map)
  }

  private fun presentResult(
    attachment: RendererAttachment,
    map: MapHandle,
    frame: MapFrame,
    result: RenderFrameResult,
    captureProjection: Boolean,
  ): FrameResult {
    when (checkFrameResult(map, result)) {
      FrameCheck.Present -> Unit
      FrameCheck.Retry -> return retry(attachment)
      FrameCheck.AwaitUpdate -> return FrameResult.AwaitUpdate
    }
    if (
      (frame.target is ExportedRingTarget || frame.target is ReadbackTarget) &&
        result.view.extent != frame.target.extent.toLogicalExtent()
    ) {
      return retry(attachment)
    }
    var presentedResult = result
    try {
      if (attachment.acquiresFrames) {
        val acquired = map.acquireFrame() ?: return retry(attachment)
        try {
          presentedResult = acquired.getResult()
          val info = acquired.getInfo()
          frame.slot = info.slot.toInt()
          val renderedExtent =
            MapExtent.fromPhysical(info.width.toInt(), info.height.toInt(), info.scaleFactor)
          frame.renderedExtent = renderedExtent
          val target = frame.target
          if (target is ExportedRingTarget && target.extent != renderedExtent) {
            frame.target = target.copy(extent = renderedExtent)
          }
          frame.acquiredFrame = acquired
          acquired.withProducerSync { sync -> attachment.host.awaitProducerSync(sync) }
        } catch (error: Throwable) {
          frame.acquiredFrame = null
          acquired.release(GpuSync(GpuSyncKind.CPU_COMPLETE))
          throw error
        }
        val token = attachment.attachToken
        frame.releaseAfterReads = { consumerCompleted ->
          if (consumerCompleted) {
            // The host's reads have finished on the CPU timeline by now.
            acquired.release(GpuSync(GpuSyncKind.CPU_COMPLETE))
          } else if (attachment.callerDriven) {
            var releasedFrame = false
            try {
              attachment.host.withRendererAccess {
                // Release and detach together on the renderer thread so no draw reuses this slot
                // and OpenGL frees its graphics objects instead of leaking them on abandon.
                acquired.release(GpuSync(GpuSyncKind.CPU_COMPLETE))
                releasedFrame = true
                if (attachment.attachToken == token && attachment.map != null) {
                  attachment.closeSession()
                }
              }
            } finally {
              if (!releasedFrame) acquired.release(GpuSync(GpuSyncKind.CPU_COMPLETE))
            }
          } else {
            attachment.host.withRendererAccess {
              if (attachment.attachToken == token && attachment.map != null) {
                map.abandonTarget(keepGraphics = false)
              }
            }
            // The host's reads have finished on the CPU timeline by now.
            acquired.release(GpuSync(GpuSyncKind.CPU_COMPLETE))
          }
        }
        // The next pass lets the host release this frame once it has drawn it. A ring whose every
        // texture holds an acquired frame renders nothing more until then.
        attachment.host.requestFrame()
      }
      if (attachment.readsBack) {
        val readback =
          try {
            attachment.await(map, map.readTexture())
          } catch (error: MaplibreException) {
            if (error.status == Status.INVALID_STATE) return retry(attachment)
            throw error
          }
        val info = readback.info
        val renderedExtent =
          MapExtent.fromPhysical(
            info.width.toInt(),
            info.height.toInt(),
            frame.target.extent.scaleFactor,
          )
        frame.renderedExtent = renderedExtent
        val target = frame.target
        if (target is ReadbackTarget && target.extent != renderedExtent) {
          frame.target = target.copy(extent = renderedExtent)
        }
        frame.readback = readback
      }
    } catch (error: MaplibreException) {
      throw RecoverableFrameException(sessionFailureMessage, error)
    }
    attachment.ready = true
    return presented(map, frame, presentedResult, captureProjection)
  }

  /** A frame to ask for again, which this pass demands. */
  private fun retry(attachment: RendererAttachment): FrameResult {
    attachment.redrawRequested.store(true)
    return FrameResult.AwaitUpdate
  }

  /**
   * Renderer thread only. Re-reads the lifecycle: teardown marks the session closing before it
   * queues its release on this thread, and a target attached behind that release is never closed.
   */
  private fun ensureAttached(
    attachment: RendererAttachment,
    map: MapHandle,
    target: MapRenderTarget,
  ): Boolean {
    val extent = target.extent
    if (!canRender() || attachment.releaseRequested) return false
    val attached = attachment.target
    val live = attachment.map
    val sameTarget =
      live != null && !attachment.targetReleased && attached?.generation == target.generation
    if (sameTarget && attached.extent == extent) return true

    attachment.ready = false
    if (
      sameTarget &&
        (target is MetalSurfaceTarget ||
          target is ExportedRingTarget ||
          target is ReadbackTarget ||
          target is PlatformWindowTarget)
    ) {
      // Window surfaces, Metal layers, exported rings, and readback targets resize in place.
      try {
        attachment.await(live, live.resize(extent.toLogicalExtent()))
        if (
          target is PlatformWindowTarget ||
            (attachment.host is SurfaceController<*> && target is ExportedRingTarget)
        ) {
          // The resized window or exported ring has no image yet, so paced frames would leave the
          // surface blank until the map changes.
          live.demandFrame(FrameDemand(flags = FrameDemandFlag.FORCE))
        }
      } catch (error: MaplibreException) {
        throw sessionFailed(live, error)
      }
      resizeCount++
      attachment.target = target
      if (target is ExportedRingTarget || target is ReadbackTarget) {
        attachment.redrawRequested.store(true)
      }
      onAttached()
      return true
    }
    // Borrowed texture rings do not carry a scale factor in setTarget, so a scale-factor change on
    // a borrowed ring reattaches the target (while keeping the map and its loaded tiles).
    val canRetarget =
      live != null &&
        attached != null &&
        target !is ReadbackTarget &&
        attached.extent.scaleFactor == extent.scaleFactor
    val retargeted = canRetarget && retarget(attachment, live, target, extent)
    if (retargeted) {
      retargetCount++
      if (attachment.host is SurfaceController<*> && target is ExportedRingTarget) {
        // A restored exported ring has fresh blank buffers even if the camera has not moved.
        try {
          live.demandFrame(FrameDemand(flags = FrameDemandFlag.FORCE))
        } catch (error: MaplibreException) {
          throw sessionFailed(live, error)
        }
      }
    } else {
      // A map permits one target; detach it before borrowing the replacement target.
      attachment.closeSession()
      try {
        attach(attachment, map, target, extent)
      } catch (error: Throwable) {
        if (target.isVulkanWindow && error.isTargetLost) {
          throw RecoverableFrameException(sessionFailureMessage, error)
        }
        MapLog.e(error) { "Failed to attach a render target to the host" }
        throw error
      }
      attachCount++
    }
    attachment.target = target
    attachment.redrawRequested.store(true)
    onAttached()
    return true
  }

  private fun driverFor(target: MapRenderTarget): RenderDriverKind =
    when (target.firstSlot) {
      // Exported rings and offscreen readback targets always run on FFI's worker thread.
      is ExportedRingTarget,
      is ReadbackTarget -> RenderDriverKind.CORE_WORKER
      // Metal queues are thread-safe, so the target renders on its own worker.
      is MetalTextureTarget,
      is MetalSurfaceTarget -> RenderDriverKind.CORE_WORKER
      // The target renders with the graphics context that it creates for the window.
      is PlatformWindowTarget -> RenderDriverKind.CORE_WORKER
      // OpenGL requires the thread whose context the host made current. A Vulkan target shares
      // its queue with the host's own submissions on this thread.
      else -> RenderDriverKind.CALLER_GRAPHICS_THREAD
    }

  private fun attach(
    attachment: RendererAttachment,
    map: MapHandle,
    target: MapRenderTarget,
    extent: MapExtent,
  ) {
    val driver = driverFor(target)
    attachment.target = target
    val options = attachment.attachOptions(driver)
    (target.firstSlot as? OpenGlTextureTarget)?.makeContextCurrent?.invoke()
    val device = acquireTargetDevice(target)
    val attachCompletion: Completion<Unit> =
      try {
        map.discarding.resize(extent.toLogicalExtent())
        map.attachTarget(target, extent, device?.handle, options)
      } catch (error: Throwable) {
        device?.release(error.isTargetLost)
        throw error
      }
    attachment.attachToken++
    attachment.device = device
    attachment.deviceKey = target.deviceKey
    attachment.map = map
    attachment.driver = driver
    attachment.target = target
    try {
      attachment.updatePacing(map)
      attachment.await(map, attachCompletion)
      val renderCapabilities = map.getRenderCapabilities()
      val capabilities = renderCapabilities.flags
      attachment.acquiresFrames = RenderCapabilityFlag.FRAME_ACQUISITION in capabilities
      attachment.readsBack = target is ReadbackTarget
      if (attachment.readsBack) {
        check(RenderCapabilityFlag.READBACK in capabilities) {
          "Offscreen render target does not support texture readback"
        }
      }
      (attachment.host as? SurfaceController<*>)?.onTargetAttached(renderCapabilities)
      if (attachment.host is SurfaceController<*> && target is ExportedRingTarget) {
        // Ensure a freshly attached paced ring paints its initial frame even when static.
        map.demandFrame(FrameDemand(flags = FrameDemandFlag.FORCE))
      }
    } catch (error: Throwable) {
      // A failed attachment still needs detach or abandon before another target can attach.
      runCatching { attachment.closeSession(lost = error.isTargetLost) }
        .exceptionOrNull()
        ?.let(error::addSuppressed)
      throw error
    }
  }

  /** Whether [map] took the replacement; a refusal leaves it rendering into its old target. */
  private fun retarget(
    attachment: RendererAttachment,
    map: MapHandle,
    target: MapRenderTarget,
    extent: MapExtent,
  ): Boolean {
    // An attached target renders on the device it attached with.
    if (target.deviceKey != attachment.deviceKey) return false
    try {
      (target.firstSlot as? OpenGlTextureTarget)?.makeContextCurrent?.invoke()
      attachment.await(map, map.replaceTarget(target, extent))
      attachment.targetReleased = false
    } catch (error: MaplibreException) {
      if (target.isVulkanWindow && error.isTargetLost) throw sessionFailed(map, error)
      // A replacement belonging to another device or in another pixel format.
      if (error.status != Status.INVALID_ARGUMENT && error.status != Status.UNSUPPORTED) throw error
      return refusedTarget(error)
    }
    return true
  }

  private fun refusedTarget(error: MaplibreException): Boolean {
    MapLog.d(error) {
      "The render session would not take the host's replacement target; re-attaching instead"
    }
    return false
  }
}

private val MapRenderTarget?.isVulkanWindow: Boolean
  get() = this is PlatformWindowTarget && backend == MapRenderBackend.Vulkan

private val Throwable.isTargetLost: Boolean
  get() = this is MaplibreException && status == Status.TARGET_LOST
