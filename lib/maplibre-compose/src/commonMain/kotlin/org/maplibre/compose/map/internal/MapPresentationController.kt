package org.maplibre.compose.map.internal

import kotlin.concurrent.Volatile
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.extent
import org.maplibre.nativeffi.FrameDemand
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.RenderFrameResult
import org.maplibre.nativeffi.RenderResult

/**
 * Owns one host attachment's render target and GPU target borrows for [MapSession].
 *
 * `NonWebPresentationController` waits for target operations on the host's renderer thread. The
 * browser has one thread, which can't wait, so `WebPresentationController` finishes them in their
 * completions. Both read frame results, report render failures, and present frames the same way,
 * here.
 */
internal abstract class MapPresentationController(
  protected val isClosing: () -> Boolean,
  protected val canRender: () -> Boolean,
  protected val viewport: MapViewport,
  protected val onAttached: () -> Unit,
) {
  abstract val host: MapHostSession?

  /** The backend of the current render target, once attached. */
  abstract val backend: MapRenderBackend?

  /** Renderer-thread state, read by tests. */
  @Volatile
  var attachCount: Int = 0
    protected set

  @Volatile
  var retargetCount: Int = 0
    protected set

  @Volatile
  var resizeCount: Int = 0
    protected set

  @Volatile
  var hasRenderedAFrame: Boolean = false
    private set

  abstract fun onSurfaceAvailable(session: MapHostSession)

  abstract fun onSurfaceLost(session: MapHostSession)

  abstract fun releaseTarget(session: MapHostSession)

  /** Asks the attached renderer to free rebuildable memory without waiting on the host thread. */
  open fun reduceMemoryUse(session: MapHostSession) {}

  abstract fun requestRender(force: Boolean = false)

  /** Whether the attached render target has drawn a frame and is ready for rendered queries. */
  abstract val isReady: Boolean

  /** Direct surfaces are available only on hosts with a native presentation worker. */
  open fun updateSurface(host: MapHostSession, map: MapHandle, target: MapRenderTarget) {
    error("This host does not present direct surfaces")
  }

  abstract fun render(
    host: MapHostSession,
    map: MapHandle,
    frame: MapFrame,
    captureProjection: Boolean,
  ): FrameResult

  abstract suspend fun resume()

  abstract suspend fun release(keepHost: Boolean = true)

  /** Starts the message of every [RecoverableFrameException] that [sessionFailed] builds. */
  protected abstract val sessionFailureMessage: String

  /** What rendered the first frame, for its log line. */
  protected abstract fun describeRenderer(): String

  /** What to do with a frame result that [drainCompletedFrame] returned. */
  protected enum class FrameCheck {
    /** A frame of the current target, to present. */
    Present,

    /** A frame to ask for again. */
    Retry,

    /** The map had nothing new to draw, or a later demand took this one's place. */
    AwaitUpdate,
  }

  /**
   * Drains [map]'s completed frames and returns the one to act on: a failure first, else the latest
   * rendered frame, else the latest result. [onDrained] runs when there is one, since a result
   * answers the outstanding demand.
   */
  protected fun drainCompletedFrame(
    map: MapHandle,
    onDrained: () -> Unit,
  ): RenderFrameResult? {
    val completed =
      try {
        val results = map.drainFrameResults()
        results.firstOrNull { it.disposition == RenderResult.FAILED }
          ?: results.lastOrNull { it.disposition == RenderResult.RENDERED }
          ?: results.lastOrNull()
      } catch (error: MaplibreException) {
        // A failed target rejects new demands with its failure status.
        throw sessionFailed(map, error)
      }
    if (completed != null) onDrained()
    return completed
  }

  /** Classifies [result]. Throws for a failed target. */
  protected fun checkFrameResult(map: MapHandle, result: RenderFrameResult): FrameCheck =
    when (result.disposition) {
      RenderResult.RENDERED ->
        if (rendersCurrentTarget(map, result)) FrameCheck.Present else FrameCheck.Retry
      RenderResult.FAILED -> throw sessionFailed(map, null)
      RenderResult.NO_UPDATE,
      RenderResult.SUPERSEDED -> FrameCheck.AwaitUpdate
      else -> FrameCheck.Retry
    }

  /**
   * Whether [result] drew [map]'s current target. Replacement retires unacquired textures, and a
   * queued result can still describe the previous target.
   */
  protected fun rendersCurrentTarget(map: MapHandle, result: RenderFrameResult): Boolean =
    result.generation == map.getRenderSnapshot().generation

  /** Demands a frame from [map]. On failure, runs [onError] and throws the target's failure. */
  protected fun demandFrame(
    map: MapHandle,
    demand: FrameDemand = FrameDemand(),
    onError: () -> Unit = {},
  ) {
    try {
      map.demandFrame(demand)
    } catch (error: MaplibreException) {
      onError()
      throw sessionFailed(map, error)
    }
  }

  protected fun recordFirstFrame(extent: MapExtent) {
    if (hasRenderedAFrame) return
    hasRenderedAFrame = true
    MapLog.i { "Rendered the first map frame with ${describeRenderer()}, extent $extent" }
  }

  /** Reports a frame that the host now shows, logging the first one. */
  protected fun presented(
    map: MapHandle,
    frame: MapFrame,
    presentedResult: RenderFrameResult,
    captureProjection: Boolean,
  ): FrameResult {
    recordFirstFrame(frame.target.extent)
    return FrameResult.Rendered(
      if (captureProjection)
        viewport.captureFrameProjection(
          map = map,
          view = presentedResult.view,
          extent = frame.target.extent,
          globeRendering = presentedResult.frameTransform.globe,
        )
      else null,
    )
  }

  /**
   * Why [map]'s target failed, for the host's recovery. A target that failed for any reason accepts
   * nothing but its detach or abandon, so recovery attaches a new one, which the host bounds in
   * attempts.
   */
  protected fun sessionFailed(
    map: MapHandle,
    cause: MaplibreException?,
  ): RecoverableFrameException {
    val status = runCatching { map.getRenderSnapshot().failureStatus }.getOrNull() ?: cause?.status
    val reason = runCatching { map.getRenderFailure() }.getOrNull()?.takeIf { it.isNotBlank() }
    return RecoverableFrameException(
      "$sessionFailureMessage ($status): " + (reason ?: cause?.message ?: "no reason given"),
      cause,
      status,
    )
  }
}

internal expect fun createPresentationController(
  isClosing: () -> Boolean,
  canRender: () -> Boolean,
  viewport: MapViewport,
  onAttached: () -> Unit,
): MapPresentationController
