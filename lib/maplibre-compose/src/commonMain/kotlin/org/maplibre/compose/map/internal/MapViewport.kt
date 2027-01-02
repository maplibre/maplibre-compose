package org.maplibre.compose.map.internal

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.concurrent.Volatile
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.ProjectedPosition
import org.maplibre.compose.camera.Viewport
import org.maplibre.nativeffi.EdgeInsets
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapSnapshot
import org.maplibre.nativeffi.MapView
import org.maplibre.spatialk.geojson.Position

/** Main-thread snapshot cache, with the projection of the frame that the surface presents. */
internal class MapViewport {
  var hasViewport = false
    private set

  /** The map that [snapshot] came from. */
  private var map: MapHandle? = null
  private var snapshot: MapSnapshot? = null
  @Volatile private var geometry = MapViewportGeometry(CameraPosition(), EdgeInsets(), DpSize.Zero)

  /** The geometry of the latest render attempt, read when a surface resizes. */
  @Volatile private var renderedGeometry = geometry

  private var cachedViewport: Viewport? = null

  val generation: ULong
    get() = snapshot?.generation ?: 0uL

  val camera: CameraPosition
    get() = geometry.camera

  val size: DpSize
    get() = geometry.size

  // Keep native handles outside Compose snapshots: an older snapshot must not read a closed handle.
  private var presentedProjection: PresentedProjection? = null
  private val presentationRevision = mutableLongStateOf(0L)

  val hasPresentedProjection: Boolean
    get() = presentedProjection != null

  private data class PresentedProjection(
    val frame: MapFrameProjection,
    val destination: MapDestination,
    val scaleFactor: Double,
  ) {
    fun project(positions: List<Position>): List<ProjectedPosition>? =
      frame.project(positions)?.map { it.copy(offset = it.offset.toScreen()) }

    private fun DpOffset.toScreen(): DpOffset =
      DpOffset(
        ((x.value * frame.extent.scaleFactor + destination.left) / scaleFactor).dp,
        ((y.value * frame.extent.scaleFactor + destination.top) / scaleFactor).dp,
      )
  }

  private class FrameProjection(
    override val extent: MapExtent,
    private val map: MapHandle,
    private val view: MapView,
  ) : MapFrameProjection {
    override val anchor: MapPresentationAnchor
      get() =
        extent.presentationAnchor(view.viewport.padding, view.camera.focus.x, view.camera.focus.y)

    override fun project(positions: List<Position>): List<ProjectedPosition>? = map.convertOrNull {
      project(view, positions)
    }
  }

  fun presentFrame(
    projection: MapFrameProjection?,
    destination: MapDestination,
    scaleFactor: Double,
  ) {
    val next = projection?.let { PresentedProjection(it, destination, scaleFactor) }
    if (presentedProjection == next) return
    presentedProjection = next
    presentationRevision.longValue += 1
  }

  fun captureFrameProjection(
    map: MapHandle,
    view: MapView,
    extent: MapExtent,
  ): MapFrameProjection = FrameProjection(extent, map, view)

  fun presentationAnchor(extent: MapExtent): MapPresentationAnchor {
    val rendered = renderedGeometry
    return extent.presentationAnchor(
      rendered.insets,
      rendered.camera.focus.pivotFractionX.toDouble(),
      rendered.camera.focus.pivotFractionY.toDouble(),
    )
  }

  /** Read once on attachment, then whenever a camera event reports a newer generation. */
  fun refresh(map: MapHandle): Boolean {
    val next = map.getSnapshot()
    if (this.map === map && next.generation == snapshot?.generation) return false
    this.map = map
    snapshot = next
    geometry = next.viewportGeometry()
    cachedViewport = null
    return true
  }

  fun attach(map: MapHandle) {
    hasViewport = true
    refresh(map)
  }

  fun detach() {
    hasViewport = false
  }

  fun retire() {
    snapshot = null
    map = null
    cachedViewport = null
  }

  fun captureRenderAnchor() {
    renderedGeometry = geometry
  }

  fun getViewport(): Viewport? {
    if (!hasViewport || size == DpSize.Zero) return null
    cachedViewport?.let {
      return it
    }
    val currentSnapshot = snapshot
    val projection = map?.let { m ->
      currentSnapshot?.let { MapViewProjection(m, it.view) }
    }
    return Viewport(
        cameraPosition = camera,
        size = size,
        northDirection = geometry.northDirection,
        insets = geometry.insets.toDpPadding(),
        transformKey = currentSnapshot?.view,
      )
      .withProjection(projection)
      .also { cachedViewport = it }
  }

  fun positionFromScreenLocation(offset: DpOffset): Position? = withCurrentView { view ->
    latLngsForPixels(view, listOf(offset.toScreenPoint()), wrapped = false).single().toPosition()
  }

  fun screenLocationFromPosition(position: Position): DpOffset? = withCurrentView { view ->
    project(view, listOf(position)).single().takeIf { it.isInFront }?.offset
  }

  /** Projects through the presented frame, or through the latest snapshot without one. */
  fun projectOverlay(positions: List<Position>): List<ProjectedPosition>? {
    presentationRevision.longValue
    val presented = presentedProjection
    return if (presented != null) presented.project(positions)
    else withCurrentView { view -> project(view, positions) }
  }

  /** Runs [block] in the view of the latest snapshot, or returns null without one. */
  private inline fun <T> withCurrentView(block: MapHandle.(MapView) -> T): T? {
    val map = map ?: return null
    val view = snapshot?.view ?: return null
    return map.convertOrNull { block(view) }
  }
}
