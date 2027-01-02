package org.maplibre.compose.map.internal

import org.maplibre.compose.camera.ProjectedPosition
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.Status
import org.maplibre.spatialk.geojson.Position

/** The outcome of one [MapRenderer.render] call. */
internal sealed interface FrameResult {
  /** The optional projection of this completed image. */
  data class Rendered(val projection: MapFrameProjection? = null) : FrameResult

  /** Retain the last image and wait for an engine update. */
  data object AwaitUpdate : FrameResult
}

/** The physical pixel in a render target that contains the camera center. */
internal data class MapPresentationAnchor(val x: Int, val y: Int)

/** Returns the middle of this extent in physical pixels. */
internal fun MapExtent.centerPresentationAnchor(): MapPresentationAnchor =
  MapPresentationAnchor(x = physicalWidth / 2, y = physicalHeight / 2)

/**
 * Receives lifecycle and frames from a host. [render] lends borrowed textures within the host
 * producer-access interval. [updateSurface] configures targets presented by the native driver.
 * Lifecycle methods marshal native work through the supplied host session; [presentFrame] borrows a
 * completed projection on the Compose thread.
 */
internal interface MapRenderer : AutoCloseable {
  val maximumFps: Int?
    get() = null

  /**
   * Called once when the host surface becomes usable, before any frame.
   *
   * [session] stays valid until its [onSurfaceLost] completes, including while logical map closure
   * is awaiting renderer cleanup.
   */
  fun onSurfaceAvailable(session: MapHostSession) {}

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

  /** Publishes the projection of the presented frame, or null once nothing is presented. */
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
internal open class RecoverableFrameException(
  message: String,
  cause: Throwable?,
  val status: Status? = (cause as? MaplibreException)?.status,
) : IllegalStateException(message, cause)

/** A projection owned by a completed frame, published before overlay placement. */
internal interface MapFrameProjection {
  val extent: MapExtent
  val anchor: MapPresentationAnchor

  /** Null once the frame's map is released. */
  fun project(positions: List<Position>): List<ProjectedPosition>?
}
