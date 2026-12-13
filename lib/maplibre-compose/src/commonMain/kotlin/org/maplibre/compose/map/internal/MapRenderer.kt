package org.maplibre.compose.map.internal

import androidx.compose.ui.unit.DpOffset
import org.maplibre.spatialk.geojson.Position

/** The outcome of one [MapRenderer.render] call. */
internal sealed interface FrameResult {
  /** The caller owns the optional projection until it retires this completed image. */
  data class Rendered(val projection: MapFrameProjection? = null) : FrameResult

  /** Retain the last image and wait for an engine update. */
  data object AwaitUpdate : FrameResult

  /** The target is temporarily unavailable; retry on a later frame. */
  data object RetryNextFrame : FrameResult
}

/** The physical pixel in a render target that contains the padded camera center. */
internal data class MapPresentationAnchor(val x: Int, val y: Int)

/** Returns the unpadded center of this extent in physical pixels. */
internal fun MapExtent.centerPresentationAnchor(): MapPresentationAnchor =
  MapPresentationAnchor(x = physicalWidth / 2, y = physicalHeight / 2)

/**
 * Receives lifecycle and frames from a host. [render] lends borrowed textures within the host
 * producer-access interval. [updateSurface] configures targets presented by the native driver.
 * Lifecycle methods marshal native work through the supplied host session; [presentFrame] borrows a
 * completed projection on the Compose thread.
 */
internal interface MapRenderer : AutoCloseable {
  /** The backend this renderer needs MapLibre Native to render with. */
  val backend: MapRenderBackend

  val maximumFps: Int?
    get() = null

  /**
   * Called once when the host surface becomes usable, before any frame.
   *
   * [session] stays valid until its [onSurfaceLost] completes, including while logical map closure
   * is awaiting renderer cleanup.
   */
  fun onSurfaceAvailable(session: MapHostSession) {}

  /** Called when the surface size or scale factor changed, before the next frame. */
  fun onSurfaceChanged(extent: MapExtent) {}

  /** Applies a direct surface or pacing change. The native driver renders and presents it. */
  fun updateSurface(host: MapHostSession, target: MapRenderTarget) {}

  /**
   * Renders into [frame]'s target on [host]. Frames from a replaced host are ignored. When
   * [captureProjection] is true, acquires the completed image's projection before returning, while
   * renderer access is still held. Surface presenters that do not composite overlays leave this
   * false to avoid allocating an unused snapshot.
   */
  fun render(
    host: MapHostSession,
    frame: MapFrame,
    captureProjection: Boolean = false,
  ): FrameResult

  /** Borrows the surface-owned projection until the surface replaces or clears the presentation. */
  fun presentFrame(
    projection: MapFrameProjection?,
    destination: MapDestination,
    scaleFactor: Double,
  ) {}

  /**
   * Returns the camera anchor for the most recent [render] attempt at [extent]. The surface stores
   * this value with a completed target so that a later resize can preserve its screen position.
   */
  fun presentationAnchor(extent: MapExtent): MapPresentationAnchor =
    extent.centerPresentationAnchor()

  /**
   * Called before this host releases its targets. Late loss from a replaced host is ignored.
   *
   * The renderer must drop them without freeing them; the host owns them. A new surface may follow
   * via [onSurfaceAvailable].
   */
  fun onSurfaceLost(session: MapHostSession) {}

  /**
   * Called when the host's surface went away while [session] stays, such as when the app goes to
   * the background. The renderer lets go of the surface and keeps its render session, so the next
   * surface the host offers reuses the session's renderer and tiles. Once this returns, the host
   * may destroy the surface. Hosts that do not retain their render session across surfaces call
   * [onSurfaceLost] instead.
   */
  fun onTargetLost(session: MapHostSession) {}
}

/** A graphics failure for which rebuilding the render session can produce a usable later frame. */
internal open class RecoverableFrameException(message: String, cause: Throwable?) :
  IllegalStateException(message, cause)

/** A projection owned by a completed frame, published before overlay placement. */
internal interface MapFrameProjection : AutoCloseable {
  val extent: MapExtent
  val anchor: MapPresentationAnchor

  fun screenLocation(position: Position): DpOffset

  fun screenLocations(
    positions: List<Position>,
    checkOcclusion: BooleanArray? = null,
  ): List<DpOffset?> =
    List(positions.size) { index ->
      val position = positions[index]
      if (checkOcclusion != null && checkOcclusion[index] && isOccluded(position)) null
      else screenLocation(position)
    }

  fun isOccluded(position: Position): Boolean = false
}
