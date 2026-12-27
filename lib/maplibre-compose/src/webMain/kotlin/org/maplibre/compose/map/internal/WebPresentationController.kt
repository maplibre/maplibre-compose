package org.maplibre.compose.map.internal

import kotlinx.coroutines.CompletableDeferred
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.extent
import org.maplibre.nativeffi.FrameDemand
import org.maplibre.nativeffi.FrameDemandFlag
import org.maplibre.nativeffi.GpuDeviceDescriptor
import org.maplibre.nativeffi.GpuDeviceHandle
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKind
import org.maplibre.nativeffi.GpuSyncKindFlag
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.RenderAttachOptions
import org.maplibre.nativeffi.RenderCapabilityFlag
import org.maplibre.nativeffi.RenderDriverKind
import org.maplibre.nativeffi.RenderFrameResult
import org.maplibre.nativeffi.RenderTarget
import org.maplibre.nativeffi.Status
import org.maplibre.nativeffi.Wake
import org.maplibre.nativeffi.WebCanvasTarget
import org.maplibre.nativeffi.WebGlBorrowedTexturesTarget
import org.maplibre.nativeffi.WebGlContextDescriptor
import org.maplibre.nativeffi.WebObject

internal actual fun createPresentationController(
  backend: MapRenderBackend,
  isClosing: () -> Boolean,
  canRender: () -> Boolean,
  viewport: MapViewport,
  onAttached: () -> Unit,
): MapPresentationController =
  WebPresentationController(backend, isClosing, canRender, viewport, onAttached)

/**
 * One host attachment owns its render session on the browser's only thread.
 *
 * That thread can't block, so attaching, replacing a target, and releasing start a session
 * operation and finish in its completion. The session's driver work runs inside a frame pass, or in
 * a queued task when it arrives outside one.
 */
internal class WebPresentationController(
  backend: MapRenderBackend,
  isClosing: () -> Boolean,
  canRender: () -> Boolean,
  viewport: MapViewport,
  onAttached: () -> Unit,
) : MapPresentationController(backend, isClosing, canRender, viewport, onAttached) {
  private var attachment: WebAttachment? = null

  override val sessionFailureMessage: String
    get() = "The browser MapLibre render session failed"

  override fun describeRenderer(): String = "WebGL2"

  private enum class Phase {
    Detached,
    Attaching,
    Ready,
    Retargeting,
    Closing,
  }

  private inner class WebAttachment(val host: MapHostSession) {
    var phase: Phase = Phase.Detached
    var map: MapHandle? = null
    /** Monotonic per target attachment so stale completions cannot mutate a later reattach. */
    var attachToken: Long = 0L
    var acquiresFrames: Boolean = false
    var ready: Boolean = false
    var target: MapRenderTarget? = null
    /** The wrapped WebGL context that [map] renders on. It outlives the target attachment. */
    var device: GpuDeviceHandle? = null
    var deviceKey: Any? = null
    var demandPending: Boolean = false
    var redrawRequested: Boolean = false
    var forceRedraw: Boolean = false
    var releaseRequested: Boolean = false
    var serviceQueued: Boolean = false
    var servicing: Boolean = false
    var rendering: Boolean = false
    var onGlStateMutated: () -> Unit = {}
    var pendingClose: CompletableDeferred<Unit>? = null
    val released: CompletableDeferred<Unit> = CompletableDeferred()

    fun attachOptions(): RenderAttachOptions =
      RenderAttachOptions(
        driver = RenderDriverKind.CALLER_GRAPHICS_THREAD,
        producerSyncKinds = GpuSyncKindFlag.QUEUE_ORDER or GpuSyncKindFlag.CPU_COMPLETE,
        frameWake = Wake { if (!releaseRequested && !rendering) host.requestFrame() },
        // Demanding at once, rather than in the next frame pass, lets the map prepare the frame
        // in its own tasks before that pass, so the pass can draw it. A paused host gets no demand.
        redrawWake =
          Wake {
            redrawRequested = true
            if (!releaseRequested) {
              if (!rendering && phase == Phase.Ready && host.drawsFrames) {
                queueDemand(this)
              }
              host.requestFrame()
            }
          },
        // A ready Compose map's work runs in the next frame pass, inside Compose's GL period.
        driverWorkWake =
          Wake {
            if (phase == Phase.Ready && !releaseRequested && target is WebGlBorrowedRenderTarget) {
              if (!rendering) host.requestFrame()
            } else {
              scheduleService()
            }
          },
      )

    fun scheduleService() {
      if (serviceQueued || map == null) return
      serviceQueued = true
      val queued = host.enqueueRenderer {
        serviceQueued = false
        serviceNow(notifyHostGlState = true)
      }
      if (!queued) serviceQueued = false
    }

    /**
     * Runs the map's queued driver work. Outside Compose's `WebGLRenderTarget.render`,
     * [notifyHostGlState] tells Skiko that its cached GL state is stale.
     */
    fun serviceNow(notifyHostGlState: Boolean) {
      val current = map ?: return
      if (servicing) return
      servicing = true
      try {
        current.serviceDriverWork()
      } catch (error: MaplibreException) {
        if (error.status != Status.INVALID_STATE && error.status != Status.BUSY) {
          MapLog.d(error) { "Browser render target driver service failed" }
        }
      } finally {
        servicing = false
        if (notifyHostGlState) onGlStateMutated()
      }
    }

    /**
     * Detaches [map]'s target, then calls [onClosed]. A close already in progress takes [onClosed].
     */
    fun startCloseSession(onClosed: (() -> Unit)? = null) {
      val closing = map
      if (closing == null) {
        phase = Phase.Detached
        onClosed?.invoke()
        return
      }
      if (phase == Phase.Closing) {
        if (onClosed != null) pendingClose?.invokeOnCompletion { onClosed() }
        return
      }
      phase = Phase.Closing
      ready = false
      demandPending = false
      redrawRequested = false
      forceRedraw = false
      val done = CompletableDeferred<Unit>()
      pendingClose = done
      if (onClosed != null) done.invokeOnCompletion { onClosed() }

      val closingToken = attachToken
      val completion =
        try {
          closing.detachTarget()
        } catch (error: Throwable) {
          MapLog.w(error) { "Could not detach browser render target; abandoning" }
          val _ = runCatching { closing.abandonTarget(keepGraphics = false) }
          finishCloseSession(closingToken, done)
          return
        }
      completion.asDeferred().invokeOnCompletion { error ->
        if (error != null) {
          MapLog.w(error) { "Browser render target detach failed" }
        }
        finishCloseSession(closingToken, done)
      }
      serviceNow(notifyHostGlState = true)
      if (!done.isCompleted) scheduleService()
    }

    private fun finishCloseSession(closingToken: Long, done: CompletableDeferred<Unit>) {
      if (attachToken == closingToken) {
        attachToken++
        map = null
        acquiresFrames = false
        target = null
        ready = false
        demandPending = false
        redrawRequested = false
      }
      if (phase == Phase.Closing) phase = Phase.Detached
      if (pendingClose === done) pendingClose = null
      done.complete(Unit)
    }

    fun closeDevice() {
      val current = device ?: return
      device = null
      deviceKey = null
      runCatching { current.close() }
        .onFailure { MapLog.w(it) { "Failed to close browser GPU device" } }
    }

    fun startRelease() {
      if (releaseRequested) return
      releaseRequested = true
      ready = false
      startCloseSession {
        closeDevice()
        released.complete(Unit)
      }
    }
  }

  override val host: MapHostSession?
    get() = attachment?.host

  override fun onSurfaceAvailable(session: MapHostSession) {
    val previous = attachment
    if (previous?.host !== session) {
      previous?.startRelease()
      attachment = WebAttachment(session)
    }
    session.requestFrame()
  }

  override fun onSurfaceLost(session: MapHostSession) {
    val current = attachment?.takeIf { it.host === session } ?: return
    attachment = null
    current.startRelease()
  }

  /** Browser hosts keep their target until they lose their surface, so none calls this. */
  override fun releaseTarget(session: MapHostSession) = Unit

  override fun requestRender(force: Boolean) {
    val current = attachment ?: return
    current.redrawRequested = true
    if (force) current.forceRedraw = true
    if (
      !current.rendering &&
        current.phase == Phase.Ready &&
        !current.releaseRequested &&
        current.host.drawsFrames
    ) {
      queueDemand(current)
    }
    current.host.requestFrame()
  }

  override val isReady: Boolean
    get() {
      val current = attachment ?: return false
      return !isClosing() && !current.releaseRequested && current.ready && current.map != null
    }

  override suspend fun resume() {
    val current = attachment ?: return
    if (current.releaseRequested) {
      current.released.await()
      if (attachment === current) {
        attachment = WebAttachment(current.host)
        current.host.requestFrame()
      }
    } else {
      current.host.requestFrame()
    }
  }

  override suspend fun release(keepHost: Boolean) {
    val current = attachment ?: return
    current.startRelease()
    current.released.await()
    if (!keepHost && attachment === current) {
      attachment = null
    }
  }

  override fun render(
    host: MapHostSession,
    map: MapHandle,
    frame: MapFrame,
    captureProjection: Boolean,
  ): FrameResult {
    val current = attachment?.takeIf { it.host === host } ?: return FrameResult.AwaitUpdate
    val renderTarget = frame.target
    if (renderTarget.extent.isEmpty || !canRender() || current.releaseRequested) {
      return FrameResult.AwaitUpdate
    }

    current.onGlStateMutated = (renderTarget as? WebGlBorrowedRenderTarget)?.onGlStateMutated ?: {}

    viewport.captureRenderAnchor()

    when (current.phase) {
      Phase.Attaching,
      Phase.Retargeting,
      Phase.Closing -> {
        current.serviceNow(notifyHostGlState = false)
        return FrameResult.AwaitUpdate
      }
      Phase.Detached -> {
        startAttach(current, map, renderTarget)
        return FrameResult.AwaitUpdate
      }
      Phase.Ready -> Unit
    }

    val attachedMap = current.map ?: return FrameResult.AwaitUpdate
    val attached = checkNotNull(current.target)
    if (!matchesTarget(attached, renderTarget)) {
      retargetOrReattach(current, attachedMap, attached, renderTarget)
      return FrameResult.AwaitUpdate
    }

    current.rendering = true
    try {
      // Demanded before the service below, so that the service draws the frame.
      queueDemand(current)
      current.serviceNow(notifyHostGlState = false)

      val completed = drainCompletedFrame(attachedMap) { current.demandPending = false }

      val outcome =
        if (completed == null) {
          FrameResult.AwaitUpdate
        } else {
          presentResult(current, attachedMap, frame, completed, captureProjection)
        }

      if (current.redrawRequested && !current.demandPending) {
        // Demanded now that the acquired frame went back, rather than in the next pass, so that the
        // map samples its animations before the next display frame.
        queueDemand(current)
        current.host.requestFrame()
      }
      return outcome
    } finally {
      current.rendering = false
    }
  }

  private fun startAttach(
    current: WebAttachment,
    map: MapHandle,
    target: MapRenderTarget,
  ) {
    val options = current.attachOptions()
    val attachCompletion =
      try {
        map.discarding.resize(target.extent.toLogicalExtent())
        when (target) {
          is WebGlBorrowedRenderTarget -> {
            val device = ensureWebGlDevice(current, target)
            target.withFfiTarget { map.attachTarget(it, device, options) }
          }
          is WebCanvasRenderTarget -> {
            current.closeDevice()
            WebObject.of(target.canvas).use { canvas ->
              val ffiTarget =
                RenderTarget.WebCanvas(
                  WebCanvasTarget(
                    logicalSize = target.extent.toLogicalSize(),
                    canvas = canvas.handle,
                  ),
                )
              map.attachTarget(ffiTarget, device = null, options = options)
            }
          }
          else -> error("Unsupported browser render target: $target")
        }
      } catch (error: MaplibreException) {
        throw RecoverableFrameException(
          "Failed to attach browser MapLibre target (${error.status}): ${error.message}",
          error,
        )
      }

    val token = ++current.attachToken
    current.map = map
    current.target = target
    current.phase = Phase.Attaching
    current.acquiresFrames =
      RenderCapabilityFlag.FRAME_ACQUISITION in map.getRenderCapabilities().flags

    attachCompletion.asDeferred().invokeOnCompletion { error ->
      if (current.attachToken != token) return@invokeOnCompletion
      if (error != null) {
        MapLog.e(error) { "Browser MapLibre render target failed to attach" }
        current.startCloseSession()
        return@invokeOnCompletion
      }
      if (current.releaseRequested) {
        current.startCloseSession()
        return@invokeOnCompletion
      }
      current.phase = Phase.Ready
      current.ready = true
      current.redrawRequested = true
      attachCount++
      onAttached()
      if (current.host.drawsFrames) queueDemand(current)
      current.host.requestFrame()
    }

    current.serviceNow(notifyHostGlState = false)
    if (current.phase == Phase.Attaching) current.scheduleService()
  }

  private fun ensureWebGlDevice(
    current: WebAttachment,
    target: WebGlBorrowedRenderTarget,
  ): GpuDeviceHandle {
    val existing = current.device
    if (existing != null && current.deviceKey === target.deviceKey) return existing
    current.closeDevice()
    val created =
      WebObject.of(target.gl).use { gl ->
        GpuDeviceHandle.wrap(GpuDeviceDescriptor.WebGl(WebGlContextDescriptor(gl.handle)))
      }
    current.device = created
    current.deviceKey = target.deviceKey
    return created
  }

  private fun matchesTarget(attached: MapRenderTarget, next: MapRenderTarget): Boolean =
    when {
      attached is WebGlBorrowedRenderTarget && next is WebGlBorrowedRenderTarget ->
        attached.deviceKey === next.deviceKey &&
          attached.generation == next.generation &&
          attached.extent == next.extent
      attached is WebCanvasRenderTarget && next is WebCanvasRenderTarget ->
        attached.generation == next.generation && attached.extent == next.extent
      else -> false
    }

  private fun retargetOrReattach(
    current: WebAttachment,
    map: MapHandle,
    attached: MapRenderTarget,
    next: MapRenderTarget,
  ) {
    // Borrowed rings do not carry a scale factor in setTarget, so a scale-factor change on a
    // borrowed ring reattaches the target (while keeping the map and its loaded tiles).
    val scaleChanged = attached.extent.scaleFactor != next.extent.scaleFactor
    val sameBorrowedDevice =
      attached is WebGlBorrowedRenderTarget &&
        next is WebGlBorrowedRenderTarget &&
        attached.deviceKey === next.deviceKey
    val sameCanvas =
      attached is WebCanvasRenderTarget &&
        next is WebCanvasRenderTarget &&
        attached.generation == next.generation

    when {
      sameCanvas -> {
        // The map resizes its canvas and updates its scale factor in place.
        current.target = next
        map.discarding.resize(next.extent.toLogicalExtent())
        resizeCount++
        onAttached()
        current.redrawRequested = false
        current.forceRedraw = false
        current.demandPending = true
        demandFrame(map, FrameDemand(flags = FrameDemandFlag.FORCE)) {
          current.demandPending = false
        }
        current.serviceNow(notifyHostGlState = false)
        current.host.requestFrame()
      }
      sameBorrowedDevice && !scaleChanged -> {
        current.phase = Phase.Retargeting
        current.ready = false
        current.demandPending = false
        val token = current.attachToken
        val completion = next.withFfiTarget { map.setTarget(it) }
        completion.asDeferred().invokeOnCompletion { error ->
          if (current.attachToken != token) return@invokeOnCompletion
          if (error != null) {
            MapLog.w(error) { "Browser render target replacement failed; reattaching" }
            current.startCloseSession { if (!current.releaseRequested) current.host.requestFrame() }
            return@invokeOnCompletion
          }
          if (current.releaseRequested) {
            current.startCloseSession()
            return@invokeOnCompletion
          }
          current.target = next
          current.phase = Phase.Ready
          current.ready = true
          current.redrawRequested = true
          // A new texture needs pixels even when the camera and style are unchanged.
          current.forceRedraw = true
          retargetCount++
          onAttached()
          if (current.host.drawsFrames) queueDemand(current)
          current.host.requestFrame()
        }
        current.serviceNow(notifyHostGlState = false)
        if (current.phase == Phase.Retargeting) current.scheduleService()
      }
      else -> {
        // A map permits one target; detach it before attaching the replacement target.
        current.startCloseSession {
          if (!current.releaseRequested) current.host.requestFrame()
        }
      }
    }
  }

  private fun presentResult(
    current: WebAttachment,
    map: MapHandle,
    frame: MapFrame,
    result: RenderFrameResult,
    captureProjection: Boolean,
  ): FrameResult {
    when (checkFrameResult(map, result)) {
      FrameCheck.Present -> Unit
      FrameCheck.Retry -> return retry(current)
      FrameCheck.AwaitUpdate -> return FrameResult.AwaitUpdate
    }

    var presentedResult = result
    try {
      if (current.acquiresFrames) {
        val acquired = map.acquireFrame() ?: return retry(current)
        try {
          presentedResult = acquired.getResult()
        } finally {
          // MapLibre and Skiko submit to the same WebGL2 context on this thread, so queue order
          // makes Skiko read after MapLibre's draw, and the frame can go back now.
          acquired.release(GpuSync(GpuSyncKind.QUEUE_ORDER))
        }
      }
    } catch (error: MaplibreException) {
      throw RecoverableFrameException(sessionFailureMessage, error)
    }

    current.ready = true
    return presented(map, frame, presentedResult, captureProjection)
  }

  /** A frame to ask for again, which the next pass demands. */
  private fun retry(current: WebAttachment): FrameResult {
    current.redrawRequested = true
    return FrameResult.AwaitUpdate
  }

  /** Demands a frame once the map has asked for a redraw, one demand at a time. */
  private fun queueDemand(current: WebAttachment) {
    val map = current.map ?: return
    if (current.demandPending || !current.redrawRequested) return
    val demand =
      if (current.forceRedraw) FrameDemand(flags = FrameDemandFlag.FORCE) else FrameDemand()
    current.redrawRequested = false
    current.forceRedraw = false
    current.demandPending = true
    demandFrame(map, demand) { current.demandPending = false }
  }

  private inline fun <T> WebGlBorrowedRenderTarget.withFfiTarget(block: (RenderTarget) -> T): T =
    WebObject.of(texture).use { texture ->
      block(
        RenderTarget.WebGlBorrowedTextures(
          WebGlBorrowedTexturesTarget(
            logicalSize = extent.toLogicalSize(),
            physicalWidth = extent.physicalWidth.toUInt(),
            physicalHeight = extent.physicalHeight.toUInt(),
            textures = listOf(texture.handle),
          ),
        ),
      )
    }
}
