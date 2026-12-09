package org.maplibre.compose.map.internal

import kotlin.concurrent.Volatile
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.extent
import org.maplibre.nativeffi.FrameDemand
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapView
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.RenderFrameResult
import org.maplibre.nativeffi.RenderResult
import org.maplibre.nativeffi.RenderSessionHandle

/**
 * Owns one host attachment's render session and GPU target borrows for [MapSession].
 *
 * `NonWebPresentationController` waits for session operations on the host's renderer thread. The
 * browser has one thread, which can't wait, so `WebPresentationController` finishes them in their
 * completions. Both read frame results, report session failures, and present frames the same way,
 * here.
 */
internal abstract class MapPresentationController(
  var backend: MapRenderBackend,
  protected val isClosing: () -> Boolean,
  protected val canRender: () -> Boolean,
  protected val viewport: MapViewport,
  protected val onAttached: () -> Unit,
) {
  abstract val host: MapHostSession?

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

  /**
   * Renderer thread. Asks [session]'s render session to free memory it can rebuild, without
   * waiting. Does nothing without a render session, or once it is being released.
   */
  open fun reduceMemoryUse(session: MapHostSession) {}

  abstract fun requestRender()

  abstract fun readySession(): RenderSessionHandle?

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
   * Drains [session]'s completed frames and returns the one to act on: a failure first, else the
   * latest rendered frame, else the latest result. [onDrained] runs when there is one, since a
   * result answers the outstanding demand.
   */
  protected fun drainCompletedFrame(
    session: RenderSessionHandle,
    onDrained: () -> Unit,
  ): RenderFrameResult? {
    val completed =
      try {
        val results = session.drainFrameResults()
        results.firstOrNull { it.disposition == RenderResult.FAILED }
          ?: results.lastOrNull { it.disposition == RenderResult.RENDERED }
          ?: results.lastOrNull()
      } catch (error: MaplibreException) {
        // A failed session rejects new demands with its failure status.
        throw sessionFailed(session, error)
      }
    if (completed != null) onDrained()
    return completed
  }

  /**
   * Classifies [result]. Throws for a failed session.
   *
   * [targetGeneration] is the session's generation for its current target when known, or null to
   * read it from the session.
   */
  protected fun checkFrameResult(
    session: RenderSessionHandle,
    result: RenderFrameResult,
    targetGeneration: ULong?,
  ): FrameCheck =
    when (result.disposition) {
      RenderResult.RENDERED ->
        if (rendersCurrentTarget(session, result, targetGeneration)) FrameCheck.Present
        else FrameCheck.Retry
      RenderResult.FAILED -> throw sessionFailed(session, null)
      RenderResult.NO_UPDATE,
      RenderResult.SUPERSEDED -> FrameCheck.AwaitUpdate
      else -> FrameCheck.Retry
    }

  /**
   * Whether [result] drew the session's current target. Replacement retires unacquired textures,
   * and a queued result can still describe the previous target.
   */
  protected fun rendersCurrentTarget(
    session: RenderSessionHandle,
    result: RenderFrameResult,
    targetGeneration: ULong?,
  ): Boolean = result.generation == (targetGeneration ?: session.getSnapshot().generation)

  /**
   * Demands a frame from [session]. On failure, runs [onError] and throws the session's failure.
   */
  protected fun demandFrame(
    session: RenderSessionHandle,
    demand: FrameDemand = FrameDemand(),
    onError: () -> Unit = {},
  ) {
    try {
      session.demandFrame(demand)
    } catch (error: MaplibreException) {
      onError()
      throw sessionFailed(session, error)
    }
  }

  /** Reports a frame that the host now shows, logging the first one. */
  protected fun presented(
    map: MapHandle,
    frame: MapFrame,
    presentedView: MapView,
    captureProjection: Boolean,
  ): FrameResult {
    if (!hasRenderedAFrame) {
      hasRenderedAFrame = true
      MapLog.i {
        "Rendered the first map frame with ${describeRenderer()}, extent ${frame.target.extent}"
      }
    }
    return FrameResult.Rendered(
      if (captureProjection)
        viewport.captureFrameProjection(map, presentedView, frame.target.extent)
      else null,
    )
  }

  /**
   * Why [session] failed, for the host's recovery. A session that failed for any reason accepts
   * nothing but its release, so recovery attaches a new one, which the host bounds in attempts.
   */
  protected fun sessionFailed(
    session: RenderSessionHandle,
    cause: MaplibreException?,
  ): RecoverableFrameException {
    val status = runCatching { session.getSnapshot().failureStatus }.getOrNull()
    val reason = runCatching { session.getFailure() }.getOrNull()?.takeIf { it.isNotBlank() }
    return RecoverableFrameException(
      "$sessionFailureMessage (${status ?: cause?.status}): " +
        (reason ?: cause?.message ?: "no reason given"),
      cause,
    )
  }
}

internal expect fun createPresentationController(
  backend: MapRenderBackend,
  isClosing: () -> Boolean,
  canRender: () -> Boolean,
  viewport: MapViewport,
  onAttached: () -> Unit,
): MapPresentationController
