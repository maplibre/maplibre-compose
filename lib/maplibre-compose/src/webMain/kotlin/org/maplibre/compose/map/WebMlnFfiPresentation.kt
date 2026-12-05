package org.maplibre.compose.map

import kotlinx.coroutines.CompletableDeferred
import org.maplibre.compose.logging.MapLog
import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.mlnffi.MlnFfiFrameResult
import org.maplibre.compose.mlnffi.MlnFfiMapFrame
import org.maplibre.compose.mlnffi.MlnFfiMapHostSession
import org.maplibre.compose.mlnffi.MlnFfiRecoverableFrameException
import org.maplibre.compose.mlnffi.MlnFfiRenderTarget
import org.maplibre.compose.mlnffi.WebCanvasRenderTarget
import org.maplibre.compose.mlnffi.WebGlBorrowedRenderTarget
import org.maplibre.nativeffi.FrameDemand
import org.maplibre.nativeffi.FrameDemandFlag
import org.maplibre.nativeffi.GpuDeviceHandle
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKind
import org.maplibre.nativeffi.GpuSyncKindFlag
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.OpenGlContextDescriptor
import org.maplibre.nativeffi.RenderDriverKind
import org.maplibre.nativeffi.RenderFrameResult
import org.maplibre.nativeffi.RenderResult
import org.maplibre.nativeffi.RenderSessionAttachOptions
import org.maplibre.nativeffi.RenderSessionCapabilityFlag
import org.maplibre.nativeffi.RenderSessionHandle
import org.maplibre.nativeffi.RenderTarget
import org.maplibre.nativeffi.Status
import org.maplibre.nativeffi.Wake
import org.maplibre.nativeffi.WebCanvasTarget
import org.maplibre.nativeffi.WebGlBorrowedTexture
import org.maplibre.nativeffi.WebGlBorrowedTexturesTarget
import org.maplibre.nativeffi.WebGlContextDescriptor
import org.maplibre.nativeffi.WebObject

internal actual fun createMlnFfiPresentation(
  backend: MapRenderBackend,
  isClosing: () -> Boolean,
  canRender: () -> Boolean,
  getLogger: () -> MapLog?,
  viewport: NativeViewport,
  onAttached: () -> Unit,
): MlnFfiPresentationController =
  WebMlnFfiPresentation(backend, isClosing, canRender, getLogger, viewport, onAttached)

/**
 * One host attachment owns its render session on the browser's only thread.
 *
 * That thread can't block, so attaching, replacing a target, and releasing start a session
 * operation and finish in its completion. The session's driver work runs inside a frame pass, or in
 * a queued task when it arrives outside one.
 */
internal class WebMlnFfiPresentation(
  override var backend: MapRenderBackend,
  private val isClosing: () -> Boolean,
  private val canRender: () -> Boolean,
  private val getLogger: () -> MapLog?,
  private val viewport: NativeViewport,
  private val onAttached: () -> Unit,
) : MlnFfiPresentationController {
  private val logger
    get() = getLogger()

  private var attachment: WebAttachment? = null
  override var attachCount: Int = 0
    private set

  override var retargetCount: Int = 0
    private set

  override var resizeCount: Int = 0
    private set

  override var hasRenderedAFrame: Boolean = false
    private set

  private enum class Phase {
    Detached,
    Attaching,
    Ready,
    Retargeting,
    Closing,
  }

  private inner class WebAttachment(val host: MlnFfiMapHostSession) {
    var phase: Phase = Phase.Detached
    var session: RenderSessionHandle? = null
    var acquiresFrames: Boolean = false
    var ready: Boolean = false
    var target: MlnFfiRenderTarget? = null
    var targetGeneration: ULong? = null
    /** The wrapped WebGL context that [session] renders on. It outlives the session. */
    var device: GpuDeviceHandle? = null
    var deviceKey: Any? = null
    var demandPending: Boolean = false
    var redrawRequested: Boolean = false
    var releaseRequested: Boolean = false
    var serviceQueued: Boolean = false
    var servicing: Boolean = false
    var rendering: Boolean = false
    var onGlStateMutated: () -> Unit = {}
    var pendingClose: CompletableDeferred<Unit>? = null
    val released: CompletableDeferred<Unit> = CompletableDeferred()

    fun attachOptions(): RenderSessionAttachOptions =
      RenderSessionAttachOptions(
        driver = RenderDriverKind.CALLER_GRAPHICS_THREAD,
        producerSyncKinds = GpuSyncKindFlag.QUEUE_ORDER or GpuSyncKindFlag.CPU_COMPLETE,
        frameWake = Wake { if (!releaseRequested && !rendering) host.requestFrame() },
        // Demanding at once, rather than in the next frame pass, lets the session prepare the frame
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
        // A ready Compose session's work runs in the next frame pass, inside Compose's GL period.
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
      if (serviceQueued || session == null) return
      serviceQueued = true
      val queued = host.enqueueRenderer {
        serviceQueued = false
        serviceNow(notifyHostGlState = true)
      }
      if (!queued) serviceQueued = false
    }

    /**
     * Runs the session's queued driver work. Outside Compose's `WebGLRenderTarget.render`,
     * [notifyHostGlState] tells Skiko that its cached GL state is stale.
     */
    fun serviceNow(notifyHostGlState: Boolean) {
      val current = session ?: return
      if (servicing) return
      servicing = true
      try {
        current.serviceDriverWork()
      } catch (error: MaplibreException) {
        if (error.status != Status.INVALID_STATE && error.status != Status.BUSY) {
          logger?.d(error) { "Browser render session driver service failed" }
        }
      } finally {
        servicing = false
        if (notifyHostGlState) onGlStateMutated()
      }
    }

    /** Releases [session], then calls [onClosed]. A close already in progress takes [onClosed]. */
    fun startCloseSession(onClosed: (() -> Unit)? = null) {
      val closing = session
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
      val done = CompletableDeferred<Unit>()
      pendingClose = done
      if (onClosed != null) done.invokeOnCompletion { onClosed() }

      val completion =
        try {
          closing.release()
        } catch (error: Throwable) {
          logger?.w(error) { "Could not release browser render session; abandoning" }
          runCatching { closing.abandon() }
          finishCloseSession(closing, done)
          return
        }
      completion.asDeferred().invokeOnCompletion { error ->
        if (error != null) {
          logger?.w(error) { "Browser render session release failed" }
        }
        finishCloseSession(closing, done)
      }
      serviceNow(notifyHostGlState = true)
      if (!done.isCompleted) scheduleService()
    }

    private fun finishCloseSession(closing: RenderSessionHandle, done: CompletableDeferred<Unit>) {
      if (session === closing) {
        session = null
        acquiresFrames = false
        target = null
        targetGeneration = null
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
        .onFailure { logger?.w(it) { "Failed to close browser GPU device" } }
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

  override val host: MlnFfiMapHostSession?
    get() = attachment?.host

  override fun onSurfaceAvailable(session: MlnFfiMapHostSession) {
    val previous = attachment
    if (previous?.host !== session) {
      previous?.startRelease()
      attachment = WebAttachment(session)
    }
    session.requestFrame()
  }

  override fun onSurfaceLost(session: MlnFfiMapHostSession) {
    val current = attachment?.takeIf { it.host === session } ?: return
    attachment = null
    current.startRelease()
  }

  /** Browser hosts keep their target until they lose their surface, so none calls this. */
  override fun releaseTarget(session: MlnFfiMapHostSession) = Unit

  override fun requestRender() {
    val current = attachment ?: return
    current.redrawRequested = true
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

  override fun readySession(): RenderSessionHandle? {
    val current = attachment ?: return null
    if (isClosing() || current.releaseRequested || !current.ready) return null
    return current.session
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
    host: MlnFfiMapHostSession,
    map: MapHandle,
    frame: MlnFfiMapFrame,
    captureProjection: Boolean,
  ): MlnFfiFrameResult {
    val current = attachment?.takeIf { it.host === host } ?: return MlnFfiFrameResult.AwaitUpdate
    val renderTarget = frame.target
    if (renderTarget.extent.isEmpty || !canRender() || current.releaseRequested) {
      return MlnFfiFrameResult.AwaitUpdate
    }

    current.onGlStateMutated = (renderTarget as? WebGlBorrowedRenderTarget)?.onGlStateMutated ?: {}

    viewport.captureRenderPadding()

    when (current.phase) {
      Phase.Attaching,
      Phase.Retargeting,
      Phase.Closing -> {
        current.serviceNow(notifyHostGlState = false)
        return MlnFfiFrameResult.AwaitUpdate
      }
      Phase.Detached -> {
        startAttach(current, map, renderTarget)
        return MlnFfiFrameResult.AwaitUpdate
      }
      Phase.Ready -> Unit
    }

    val session = current.session ?: return MlnFfiFrameResult.AwaitUpdate
    val attached = checkNotNull(current.target)
    if (!matchesTarget(attached, renderTarget)) {
      retargetOrReattach(current, session, attached, renderTarget)
      return MlnFfiFrameResult.AwaitUpdate
    }

    current.rendering = true
    try {
      // Demanded before the service below, so that the service draws the frame.
      queueDemand(current)
      current.serviceNow(notifyHostGlState = false)

      val completed =
        try {
          val results = session.drainFrameResults()
          val chosen =
            results.firstOrNull { it.disposition == RenderResult.FAILED }
              ?: results.lastOrNull { it.disposition == RenderResult.RENDERED }
              ?: results.lastOrNull()
          if (chosen != null) current.demandPending = false
          chosen
        } catch (error: MaplibreException) {
          throw sessionFailed(session, error)
        }

      val outcome =
        if (completed == null) {
          MlnFfiFrameResult.AwaitUpdate
        } else {
          presentResult(current, map, session, frame, completed, captureProjection)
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
    target: MlnFfiRenderTarget,
  ) {
    val options = current.attachOptions()
    val started =
      try {
        when (target) {
          is WebGlBorrowedRenderTarget -> {
            val device = ensureWebGlDevice(current, target)
            target.withFfiTarget { map.attach(it, device, options) }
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
              map.attach(ffiTarget, device = null, options = options)
            }
          }
          else -> error("Unsupported browser render target: $target")
        }
      } catch (error: MaplibreException) {
        throw MlnFfiRecoverableFrameException(
          "Failed to attach browser MapLibre session (${error.status}): ${error.message}",
          error,
        )
      }

    current.session = started
    current.target = target
    current.phase = Phase.Attaching
    current.acquiresFrames =
      RenderSessionCapabilityFlag.FRAME_ACQUISITION in started.getCapabilities().flags

    started.ready.asDeferred().invokeOnCompletion { error ->
      if (current.session !== started) return@invokeOnCompletion
      if (error != null) {
        logger?.e(error) { "Browser MapLibre render session failed to attach" }
        current.startCloseSession()
        return@invokeOnCompletion
      }
      if (current.releaseRequested) {
        current.startCloseSession()
        return@invokeOnCompletion
      }
      current.phase = Phase.Ready
      current.ready = true
      current.targetGeneration = started.getSnapshot().generation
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
        GpuDeviceHandle.wrapOpenGl(OpenGlContextDescriptor.WebGl(WebGlContextDescriptor(gl.handle)))
      }
    current.device = created
    current.deviceKey = target.deviceKey
    return created
  }

  private fun matchesTarget(attached: MlnFfiRenderTarget, next: MlnFfiRenderTarget): Boolean =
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
    session: RenderSessionHandle,
    attached: MlnFfiRenderTarget,
    next: MlnFfiRenderTarget,
  ) {
    // A renderer compiles its shaders for one pixel ratio, so a new scale factor needs a new one.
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
      sameCanvas && !scaleChanged -> {
        // The session resizes its own canvas.
        current.target = next
        current.targetGeneration = null
        session.discarding.resize(next.extent.toLogicalExtent())
        resizeCount++
        onAttached()
        current.redrawRequested = false
        current.demandPending = true
        try {
          session.demandFrame(FrameDemand(flags = FrameDemandFlag.FORCE))
        } catch (error: MaplibreException) {
          current.demandPending = false
          throw sessionFailed(session, error)
        }
        current.serviceNow(notifyHostGlState = false)
        current.host.requestFrame()
      }
      sameBorrowedDevice && !scaleChanged -> {
        current.phase = Phase.Retargeting
        current.ready = false
        current.demandPending = false
        val completion = next.withFfiTarget { session.setTarget(it) }
        completion.asDeferred().invokeOnCompletion { error ->
          if (current.session !== session) return@invokeOnCompletion
          if (error != null) {
            logger?.w(error) { "Browser render target replacement failed; reattaching" }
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
          current.targetGeneration = session.getSnapshot().generation
          current.redrawRequested = true
          retargetCount++
          onAttached()
          if (current.host.drawsFrames) queueDemand(current)
          current.host.requestFrame()
        }
        current.serviceNow(notifyHostGlState = false)
        if (current.phase == Phase.Retargeting) current.scheduleService()
      }
      else -> {
        // A map permits one render session; release it before attaching the replacement target.
        current.startCloseSession {
          if (!current.releaseRequested) current.host.requestFrame()
        }
      }
    }
  }

  private fun presentResult(
    current: WebAttachment,
    map: MapHandle,
    session: RenderSessionHandle,
    frame: MlnFfiMapFrame,
    result: RenderFrameResult,
    captureProjection: Boolean,
  ): MlnFfiFrameResult {
    when (result.disposition) {
      RenderResult.RENDERED -> {
        // Replacement retires unacquired textures; a queued result can still describe the old one.
        val expected = current.targetGeneration ?: session.getSnapshot().generation
        if (result.generation != expected) return retry(current)
      }
      RenderResult.FAILED -> throw sessionFailed(session, null)
      // The map had nothing new to draw, or a later demand took this one's place.
      RenderResult.NO_UPDATE,
      RenderResult.SUPERSEDED -> return MlnFfiFrameResult.AwaitUpdate
      else -> return retry(current)
    }

    var presentedView = result.view
    try {
      if (current.acquiresFrames) {
        val acquired = session.acquireFrame() ?: return retry(current)
        try {
          presentedView = acquired.getResult().view
        } finally {
          // MapLibre and Skiko submit to the same WebGL2 context on this thread, so queue order
          // makes Skiko read after MapLibre's draw, and the frame can go back now.
          acquired.release(GpuSync(GpuSyncKind.QUEUE_ORDER))
        }
      }
    } catch (error: MaplibreException) {
      throw MlnFfiRecoverableFrameException("The browser MapLibre render session failed", error)
    }

    current.ready = true
    if (!hasRenderedAFrame) {
      hasRenderedAFrame = true
      logger?.i { "Rendered the first map frame with WebGL2, extent ${frame.target.extent}" }
    }
    return MlnFfiFrameResult.Rendered(
      if (captureProjection)
        viewport.captureFrameProjection(map, presentedView, frame.target.extent)
      else null,
    )
  }

  /** A frame to ask for again, which the next pass demands. */
  private fun retry(current: WebAttachment): MlnFfiFrameResult {
    current.redrawRequested = true
    return MlnFfiFrameResult.AwaitUpdate
  }

  /** Demands a frame once the session has asked for a redraw, one demand at a time. */
  private fun queueDemand(current: WebAttachment) {
    val session = current.session ?: return
    if (current.demandPending || !current.redrawRequested) return
    current.redrawRequested = false
    current.demandPending = true
    try {
      session.demandFrame(FrameDemand())
    } catch (error: MaplibreException) {
      current.demandPending = false
      throw sessionFailed(session, error)
    }
  }

  private fun sessionFailed(
    session: RenderSessionHandle,
    cause: MaplibreException?,
  ): MlnFfiRecoverableFrameException {
    val status = runCatching { session.getSnapshot().failureStatus }.getOrNull()
    val reason = runCatching { session.getFailure() }.getOrNull()?.takeIf { it.isNotBlank() }
    return MlnFfiRecoverableFrameException(
      "The browser MapLibre render session failed (${status ?: cause?.status}): " +
        (reason ?: cause?.message ?: "no reason given"),
      cause,
    )
  }

  private inline fun <T> WebGlBorrowedRenderTarget.withFfiTarget(block: (RenderTarget) -> T): T =
    WebObject.of(texture).use { texture ->
      block(
        RenderTarget.WebGlBorrowedTextures(
          WebGlBorrowedTexturesTarget(
            logicalSize = extent.toLogicalSize(),
            physicalWidth = extent.physicalWidth.toUInt(),
            physicalHeight = extent.physicalHeight.toUInt(),
            textures = listOf(WebGlBorrowedTexture(texture.handle)),
          ),
        ),
      )
    }
}
