package org.maplibre.compose.map.internal

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.concurrent.Volatile
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.camera.Viewport
import org.maplibre.nativeffi.EdgeInsets
import org.maplibre.nativeffi.LatLng
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapSnapshot
import org.maplibre.nativeffi.MapView
import org.maplibre.nativeffi.ViewLocationInfoField
import org.maplibre.spatialk.geojson.Position

/** Main-thread snapshot cache, with the projection of the frame that the surface presents. */
internal class MapViewport {
  /** The viewport insets that the presentation asks for. */
  private var requestedInsets = EdgeInsets()

  /** The viewport insets that the map has. A new map starts without any. */
  private var appliedInsets = EdgeInsets()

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

  /** Whether the snapshot reports an animated transition or a gesture, including its momentum. */
  val cameraMoving: Boolean
    get() = snapshot?.let { it.transitionInProgress || it.gestureInProgress } == true

  val size: DpSize
    get() = geometry.size

  /** Whether the snapshot reports a gesture, including its glide and snap. */
  val gestureInProgress: Boolean
    get() = snapshot?.gestureInProgress == true

  // Keep native handles outside Compose snapshots: an older snapshot must not read a closed handle.
  private var presentedProjection: PresentedProjection? = null
  private val presentationRevision = mutableLongStateOf(0L)

  private data class PresentedProjection(
    val frame: MapFrameProjection,
    val destination: MapDestination,
    val scaleFactor: Double,
  ) {
    fun toScreen(point: DpOffset): DpOffset =
      DpOffset(
        ((point.x.value * frame.extent.scaleFactor + destination.left) / scaleFactor).dp,
        ((point.y.value * frame.extent.scaleFactor + destination.top) / scaleFactor).dp,
      )
  }

  private class FrameProjection(
    override val extent: MapExtent,
    private val map: MapHandle,
    private val view: MapView,
    private val globeRendering: Boolean,
  ) : MapFrameProjection {
    @Volatile private var closed = false

    override val anchor: MapPresentationAnchor
      get() =
        extent.presentationAnchor(view.viewport.padding, view.camera.focus.x, view.camera.focus.y)

    override fun screenLocations(
      positions: List<Position>,
      checkOcclusion: BooleanArray?,
    ): List<DpOffset?> {
      check(!closed) { "Frame projection has been closed" }
      if (positions.isEmpty()) return emptyList()
      return map.convertOrNull { projectBatch(view, positions, checkOcclusion, globeRendering) }
        ?: List(positions.size) { null }
    }

    override fun close() {
      closed = true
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
    globeRendering: Boolean,
  ): MapFrameProjection = FrameProjection(extent, map, view, globeRendering)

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

  /** Main only. Forgets the previous map's snapshot and insets before a new map starts. */
  fun reset() {
    retire()
    appliedInsets = EdgeInsets()
  }

  fun captureRenderAnchor() {
    renderedGeometry = geometry
  }

  /** Records the insets the presentation asks for. Returns whether they changed. */
  fun setInsets(padding: DpPadding): Boolean {
    val next = padding.toEdgeInsets()
    if (requestedInsets == next) return false
    requestedInsets = next
    return true
  }

  /**
   * The insets to give the map, or null when it already has them. Main only, with a usable
   * viewport: a map without one can't fit its camera into the insets.
   */
  fun takeInsetsToApply(): EdgeInsets? {
    if (requestedInsets == appliedInsets) return null
    appliedInsets = requestedInsets
    return requestedInsets
  }

  fun getViewport(): Viewport? {
    if (!hasViewport || size == DpSize.Zero) return null
    cachedViewport?.let {
      return it
    }
    val currentSnapshot = snapshot
    val projection = map?.let { m ->
      currentSnapshot?.let { MapViewProjection(m, it.view, it.globeRendering) }
    }
    return Viewport(
        cameraPosition = camera,
        size = size,
        northDirection = geometry.northDirection,
        transformKey = currentSnapshot?.view,
      )
      .withProjection(projection)
      .also { cachedViewport = it }
  }

  fun positionFromScreenLocation(offset: DpOffset): Position? = withCurrentView { view ->
    latLngsForPixels(view, listOf(offset.toScreenPoint()), wrapped = false).single().toPosition()
  }

  fun screenLocationFromPosition(position: Position): DpOffset? = withCurrentView { view ->
    pixelsForLatLngs(view, listOf(position.toLatLng())).single().toDpOffset()
  }

  fun overlayScreenLocations(
    positions: List<Position>,
    checkOcclusion: BooleanArray? = null,
  ): List<DpOffset?>? {
    require(checkOcclusion == null || checkOcclusion.size == positions.size) {
      "checkOcclusion size (${checkOcclusion?.size}) must match positions size (${positions.size})"
    }
    presentationRevision.longValue
    val presented = presentedProjection
    if (presented != null) {
      if (positions.isEmpty()) return emptyList()
      return presented.frame.screenLocations(positions, checkOcclusion).map { point ->
        point?.let(presented::toScreen)
      }
    }
    if (positions.isEmpty()) return emptyList()
    val globeRendering = snapshot?.globeRendering != false
    return withCurrentView { view ->
      projectBatch(view, positions, checkOcclusion, globeRendering)
    }
  }

  /** Runs [block] in the view of the latest snapshot, or returns null without one. */
  private inline fun <T> withCurrentView(block: MapHandle.(MapView) -> T): T? {
    val map = map ?: return null
    val view = snapshot?.view ?: return null
    return map.convertOrNull { block(view) }
  }
}

private fun MapHandle.projectBatch(
  view: MapView,
  positions: List<Position>,
  checkOcclusion: BooleanArray?,
  globeRendering: Boolean,
): List<DpOffset?> {
  if (positions.isEmpty()) return emptyList()
  if (!globeRendering || checkOcclusion == null) {
    return pixelsForLatLngs(view, positions.map { it.toLatLng() }).map { it.toDpOffset() }
  }
  val occluded = BooleanArray(positions.size)
  val visibleLatLngs = ArrayList<LatLng>(positions.size)
  for (index in positions.indices) {
    val latLng = positions[index].toLatLng()
    if (
      checkOcclusion[index] &&
        getLocationInfo(view, latLng, ViewLocationInfoField.OCCLUDED).occluded == true
    ) {
      occluded[index] = true
    } else {
      visibleLatLngs.add(latLng)
    }
  }
  if (visibleLatLngs.isEmpty()) return List(positions.size) { null }
  val points = pixelsForLatLngs(view, visibleLatLngs)
  var pointIndex = 0
  return List(positions.size) { index ->
    if (occluded[index]) null else points[pointIndex++].toDpOffset()
  }
}
