package org.maplibre.compose.map.internal

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKindFlag

/**
 * The node schedules preparation before overlay placement; the controller owns the presentation.
 */
@Composable
internal fun TextureMapSurface(
  renderer: MapRenderer,
  hostResult: MapHostResult,
  modifier: Modifier = Modifier,
  presentFrames: Boolean = true,
) {
  val controller =
    remember(renderer, hostResult) {
      TextureSurfaceController(renderer, hostResult)
    }
  // Node detachment can be temporary; composition owns the platform resources.
  DisposableEffect(controller) { onDispose { controller.close() } }
  Box(modifier.mapSurface(controller, presentFrames))
}

@OptIn(ExperimentalAtomicApi::class)
internal class TextureSurfaceController(
  private val renderer: MapRenderer,
  private val hostResult: MapHostResult,
  override val preparesOnFrame: Boolean = false,
  private var targetAvailable: Boolean = true,
  private val onFailure: ((Throwable) -> Unit)? = null,
) : ComposeMapSurface {
  private var host = (hostResult as? MapHostResult.Created)?.host
  private var createFallback = (hostResult as? MapHostResult.Created)?.createFallback
  private var session: MapHostSessionImpl? = null
  @Volatile private var requestFrame: () -> Unit = {}
  private var enabled = true
  private val failed = AtomicBoolean(false)
  @Volatile private var closed = false
  private var nextFrameId = 1L
  private var failures = 0
  private var configuredExtent = MapExtent.Empty
  private var presentation: CompletedPresentation? = null
  private var destination: MapDestination? = null
  private var presentationExtent = MapExtent.Empty
  private var destinationAnchor: MapPresentationAnchor? = null

  override val maximumFps: Int?
    get() = renderer.maximumFps

  override fun setPresentFrames(value: Boolean) {
    if (enabled == value) return
    enabled = value
    requestFrame()
  }

  /** Release only the target while a platform surface is unavailable. */
  fun setTargetAvailable(value: Boolean) {
    if (closed || targetAvailable == value) return
    targetAvailable = value
    if (value) {
      requestFrame()
    } else {
      val current = session ?: return
      clearPresentation()
      renderer.onTargetLost(current)
    }
  }

  override fun attach(requestFrame: () -> Unit) {
    this.requestFrame = requestFrame
    if (closed || failed.load()) return
    if (session != null) {
      requestFrame()
      return
    }
    when (hostResult) {
      is MapHostResult.Failed -> {
        fail(hostResult.cause ?: IllegalStateException(hostResult.diagnostic))
      }
      is MapHostResult.Created -> {
        val activeHost = host ?: return
        val session = MapHostSessionImpl(activeHost, { closed }) { this.requestFrame() }
        this.session = session
        offerSurface(session)
      }
    }
  }

  private fun offerSurface(session: MapHostSessionImpl) {
    try {
      check(
        session.enqueueRenderer {
          if (!closed && !session.retired) {
            try {
              renderer.onSurfaceAvailable(session)
              session.requestFrame()
            } catch (error: Throwable) {
              if (!session.retired) fail(error)
            }
          }
        },
      ) {
        "The map host closed before accepting its surface"
      }
    } catch (error: Throwable) {
      fail(error)
    }
  }

  override fun detach() {
    requestFrame = {}
  }

  override fun prepare(extent: MapExtent): Boolean {
    val host = host ?: return false
    if (closed || failed.load() || !enabled || !targetAvailable || extent.isEmpty) return false
    val frameId = nextFrameId++
    if (configuredExtent != extent) {
      try {
        renderer.onSurfaceChanged(extent)
        configuredExtent = extent
      } catch (error: Throwable) {
        rethrowIfFatal(error)
        clearPresentation()
        fail(error)
        return false
      }
    }
    try {
      val acquired = host.acquireFrame(extent)
      if (acquired == MapFrameAcquisition.NotReady) {
        requestFrame()
        return false
      }
      val frame = (acquired as MapFrameAcquisition.Acquired).frame
      var candidate: CompletedPresentation? = null
      try {
        host.withProducerAccess(frame) {
          when (
            val result = renderer.render(checkNotNull(session), frame, captureProjection = true)
          ) {
            is FrameResult.Rendered -> {
              // Own the handle before reading any properties or leaving producer access.
              candidate =
                CompletedPresentation(
                  target = frame.target,
                  extent = frame.renderedExtent ?: frame.target.extent,
                  slot = frame.slot,
                  projection = result.projection,
                )
              candidate!!.anchor = result.projection?.anchor ?: renderer.presentationAnchor(extent)
            }
            FrameResult.AwaitUpdate -> Unit
            FrameResult.RetryNextFrame -> requestFrame()
          }
          if (presentationExtent != extent || candidate != null) {
            destinationAnchor = candidate?.anchor ?: renderer.presentationAnchor(extent)
            presentationExtent = extent
          }
        }
        if (candidate == null) return false
        host.completeProducerAccess(frame)
        clearPresentation()
        presentation = candidate
        candidate = null
        return true
      } finally {
        try {
          candidate?.close()
        } finally {
          host.releaseFrame(frame)
        }
      }
    } catch (error: Throwable) {
      recover(error, frameId)
      return false
    }
  }

  override fun present(extent: MapExtent) {
    val completed = presentation
    if (closed || failed.load() || !enabled || extent.isEmpty || completed == null) {
      destination = null
      renderer.presentFrame(null, MapDestination(0, 0, 0, 0), 1.0)
      return
    }
    val anchor = if (presentationExtent == extent) destinationAnchor else null
    val destination =
      presentationDestination(
        completed.extent,
        completed.anchor,
        anchor
          ?: MapPresentationAnchor(
            extent.physicalWidth / 2 + completed.anchor.x - completed.extent.physicalWidth / 2,
            extent.physicalHeight / 2 + completed.anchor.y - completed.extent.physicalHeight / 2,
          ),
      )
    this.destination = destination
    renderer.presentFrame(completed.projection, destination, extent.scaleFactor)
    try {
      host?.present(destination)
    } catch (error: Throwable) {
      recover(error, nextFrameId - 1)
    }
  }

  override fun draw(scope: DrawScope) {
    val completed = presentation
    val destination = destination
    var drew = false
    if (!closed && !failed.load() && completed != null && destination != null) {
      try {
        drew = host?.draw(scope, completed.target, completed.slot, destination) == true
        if (drew && !completed.presented) {
          // Hosts throw a recoverable failure once per graphics-device change to rebuild the
          // session on the new device, so a rebuild that presents an image starts a fresh budget.
          completed.presented = true
          failures = 0
        }
        if (!drew) requestFrame()
      } catch (error: Throwable) {
        recover(error, nextFrameId - 1)
      }
    }
    if (!drew) scope.drawRect(Color.Transparent)
  }

  private fun clearPresentation() {
    renderer.presentFrame(null, MapDestination(0, 0, 0, 0), 1.0)
    val previous = presentation
    presentation = null
    destination = null
    previous?.close()
  }

  private fun recover(error: Throwable, frameId: Long) {
    rethrowIfFatal(error)
    clearPresentation()
    val fallback = createFallback
    if (error !is RecoverableFrameException || ++failures > MaxRenderRecoveryAttempts) {
      if (fallback != null) switchToFallback(fallback, error) else fail(error)
      return
    }
    MapLog.w(error) {
      "Map frame $frameId failed; rebuilding the render session (attempt $failures of $MaxRenderRecoveryAttempts)"
    }
    try {
      session?.let(renderer::onSurfaceLost)
      offerSurface(checkNotNull(session))
    } catch (recoveryError: Throwable) {
      fail(recoveryError)
    }
  }

  private fun switchToFallback(fallback: (Throwable) -> MapHost, cause: Throwable) {
    createFallback = null
    val previousHost = host
    val previousSession = session
    previousSession?.retired = true
    session = null
    host = null
    try {
      try {
        previousSession?.let(renderer::onSurfaceLost)
      } finally {
        previousHost?.let {
          runCatching { it.close() }
            .onFailure { MapLog.d(it) { "The unavailable map host failed to close" } }
        }
      }
      val nextHost = fallback(cause)
      val nextSession = MapHostSessionImpl(nextHost, { closed }) { this.requestFrame() }
      host = nextHost
      session = nextSession
      failures = 0
      configuredExtent = MapExtent.Empty
      offerSurface(nextSession)
    } catch (fallbackError: Throwable) {
      fallbackError.addSuppressed(cause)
      fail(fallbackError)
    }
  }

  private fun fail(error: Throwable) {
    rethrowIfFatal(error)
    if (!failed.compareAndSet(expectedValue = false, newValue = true)) return
    if (onFailure != null) {
      onFailure(error)
      return
    }
    MapLog.e(error) { "Map surface failed" }
    runCatching { renderer.close() }.onFailure { MapLog.e(it) { "Map renderer failed to close" } }
  }

  override fun close() {
    if (closed) return
    closed = true
    createFallback = null
    requestFrame = {}
    clearPresentation()
    val activeHost = host ?: return
    val activeSession = session
    activeSession?.retired = true
    runCatching {
      try {
        activeSession?.let(renderer::onSurfaceLost)
      } finally {
        try {
          activeHost.close()
        } finally {
          host = null
          session = null
        }
      }
    }
      .onFailure { MapLog.e(it) { "Map surface failed to close" } }
  }

  private class CompletedPresentation(
    val target: MapRenderTarget,
    val extent: MapExtent,
    val slot: Int,
    val projection: MapFrameProjection?,
  ) : AutoCloseable {
    var anchor = extent.centerPresentationAnchor()
    var presented = false

    override fun close() {
      projection?.close()
    }
  }
}

private class MapHostSessionImpl(
  private val host: MapHost,
  private val closed: () -> Boolean,
  private val onRequestFrame: () -> Unit,
) : MapHostSession {
  @Volatile var retired = false

  override val isClosed: Boolean
    get() = closed() || retired

  override val backends: RenderBackendPair
    get() = host.backends

  override val producerSyncKinds: GpuSyncKindFlag
    get() = host.producerSyncKinds

  override fun awaitProducerSync(sync: GpuSync) = host.awaitProducerSync(sync)

  override fun requestFrame() {
    if (!retired) onRequestFrame()
  }

  override fun completeConsumerAccess() = host.completeConsumerAccess()

  override fun <T> withRendererAccess(action: () -> T): T = host.withRendererAccess(action)

  override fun enqueueRenderer(action: () -> Unit): Boolean = host.enqueueRenderer(action)
}

/** Aligns [sourceAnchor] with [destinationAnchor] without scaling [extent]. */
private fun presentationDestination(
  extent: MapExtent,
  sourceAnchor: MapPresentationAnchor,
  destinationAnchor: MapPresentationAnchor,
): MapDestination {
  return MapDestination(
    left = destinationAnchor.x - sourceAnchor.x,
    top = destinationAnchor.y - sourceAnchor.y,
    width = extent.physicalWidth,
    height = extent.physicalHeight,
  )
}
