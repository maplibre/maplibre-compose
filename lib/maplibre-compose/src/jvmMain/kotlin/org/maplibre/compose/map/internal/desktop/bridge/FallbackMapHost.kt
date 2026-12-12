package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.graphics.drawscope.DrawScope
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.internal.BridgeUnavailableException
import org.maplibre.compose.map.internal.MapDestination
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapFrameAcquisition
import org.maplibre.compose.map.internal.MapHost
import org.maplibre.compose.map.internal.MapRenderTarget
import org.maplibre.compose.map.internal.RecoverableFrameException
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKindFlag

/**
 * A host whose renderer thread can outlive it, so that another host can go on rendering its map.
 */
internal interface ReplaceableMapHost : MapHost {
  /** The thread MapLibre renders this host's map on. */
  val rendererThread: MapRendererThread

  /** Whether this host has brought a frame to Compose, which proves that it can. */
  val hasPresentableFrame: Boolean

  /** Closes everything but [rendererThread], which the caller then owns. */
  fun closeKeepingRendererThread()
}

/**
 * Ends the frame during which a [FallbackMapHost] replaced its host. The render session is still
 * attached to the replaced host's target, so it is rebuilt, but no frame of the map's has failed.
 */
internal class MapHostReplacedException(message: String, cause: BridgeUnavailableException) :
  RecoverableFrameException(message, cause)

/**
 * Serves a map through [preferred], and through the host [createFallback] returns once [preferred]
 * turns out to be unavailable on this machine.
 *
 * A host learns that while it brings its first frame to Compose: reaching for Compose's graphics
 * context, attaching MapLibre to a device, or importing the frame. So the first frame decides. A
 * host that has brought a frame to Compose is never replaced.
 *
 * @param description names the window in the warning logged when the fallback takes over.
 * @param createFallback makes the fallback, which renders on the thread it is given and closes it.
 *   MapLibre is bound to that thread.
 */
internal class FallbackMapHost(
  private val preferred: ReplaceableMapHost,
  private val description: String,
  private val createFallback: (MapRendererThread) -> MapHost,
) : MapHost {
  @Volatile private var current: MapHost = preferred
  @Volatile private var preferredPresented = false

  /** Why [preferred] was replaced, until the fallback has a frame to show for it. */
  @Volatile private var unannounced: BridgeUnavailableException? = null

  /** Whether the fallback has replaced [preferred]. */
  val fellBack: Boolean
    get() = current !== preferred

  /** Whether [preferred] can still be replaced. */
  private val undecided: Boolean
    get() = !fellBack && !preferredPresented

  override val backends: RenderBackendPair
    get() = preferred.backends

  override val producerSyncKinds: GpuSyncKindFlag
    get() = current.producerSyncKinds

  override fun awaitProducerSync(sync: GpuSync) = current.awaitProducerSync(sync)

  override fun acquireFrame(extent: MapExtent): MapFrameAcquisition {
    if (undecided) {
      try {
        return preferred.acquireFrame(extent)
      } catch (error: BridgeUnavailableException) {
        fallBack(error)
      }
    }
    return current.acquireFrame(extent)
  }

  override fun <T> withProducerAccess(frame: MapFrame, action: () -> T): T {
    if (!undecided) return current.withProducerAccess(frame, action)
    try {
      return preferred.withProducerAccess(frame, action)
    } catch (error: BridgeUnavailableException) {
      fallBack(error)
      throw MapHostReplacedException(
        "The map changed to another way of drawing in $description",
        error,
      )
    }
  }

  override fun completeProducerAccess(frame: MapFrame) {
    if (!undecided) {
      current.completeProducerAccess(frame)
      announce()
      return
    }
    try {
      preferred.completeProducerAccess(frame)
      // A host that could not reach Compose's context completes without bringing the frame there.
      preferredPresented = preferred.hasPresentableFrame
    } catch (error: BridgeUnavailableException) {
      // Nothing draws this frame, and the draw that finds none asks for the fallback's first.
      fallBack(error)
    }
  }

  private fun fallBack(cause: BridgeUnavailableException) {
    current = createFallback(preferred.rendererThread)
    unannounced = cause
    try {
      preferred.closeKeepingRendererThread()
    } catch (error: Throwable) {
      rethrowIfFatal(error)
      // A host that cannot reach Compose's context cannot release what it holds there either.
      MapLog.d(error) { "The unavailable map host of $description failed to close" }
    }
  }

  /** Warns about the fallback once it has a frame, so that one that cannot start claims nothing. */
  private fun announce() {
    val cause = unannounced ?: return
    unannounced = null
    MapLog.w {
      "$description cannot share GPU memory with the map, so each map frame is copied through " +
        "system memory instead and the map renders more slowly. ${cause.message}"
    }
  }

  override fun completeConsumerAccess() {
    try {
      current.completeConsumerAccess()
    } catch (error: BridgeUnavailableException) {
      // Compose has read nothing from a host that never brought it a frame.
      if (!undecided) throw error
    }
  }

  // The frame's session takes back whatever the frame still owns, whichever host acquired it.
  override fun releaseFrame(frame: MapFrame) = current.releaseFrame(frame)

  override fun <T> withRendererAccess(action: () -> T): T = current.withRendererAccess(action)

  override fun enqueueRenderer(action: () -> Unit): Boolean = current.enqueueRenderer(action)

  override fun draw(
    scope: DrawScope,
    target: MapRenderTarget,
    slot: Int,
    destination: MapDestination,
  ): Boolean = current.draw(scope, target, slot, destination)

  override fun close() = current.close()
}
