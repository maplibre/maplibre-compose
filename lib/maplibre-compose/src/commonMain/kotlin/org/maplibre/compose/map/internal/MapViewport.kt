package org.maplibre.compose.map.internal

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.camera.Viewport
import org.maplibre.nativeffi.CameraOptions
import org.maplibre.nativeffi.CameraUpdate
import org.maplibre.nativeffi.EdgeInsets
import org.maplibre.nativeffi.LatLng
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapSnapshot
import org.maplibre.nativeffi.MapView
import org.maplibre.nativeffi.ViewConverterHandle
import org.maplibre.nativeffi.ViewLocationInfoField
import org.maplibre.spatialk.geojson.Position

/** Main-thread snapshot cache, with a separate converter borrow for presented frames. */
internal class MapViewport {
  private val insets = ViewportInsets()
  val appliedViewportInsets: EdgeInsets
    get() = insets.appliedEdgeInsets

  @Volatile private var renderedCameraPadding = EdgeInsets()

  var hasViewport = false
    private set

  /** The map that [snapshot] came from. */
  private var map: MapHandle? = null
  private var snapshot: MapSnapshot? = null
  @Volatile private var geometry = MapViewportGeometry(CameraPosition(), EdgeInsets(), DpSize.Zero)
  private var cachedConverter: ViewConverterHandle? = null
  private val converter: ViewConverterHandle?
    get() =
      cachedConverter
        ?: snapshot
          ?.view
          ?.let { view -> map?.viewConverterCreate(view) }
          ?.also { cachedConverter = it }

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
    private val lock = reentrantLock()
    private var converter: ViewConverterHandle? = null
    private var closed = false

    override val anchor: MapPresentationAnchor
      get() {
        val padding = view.camera.padding
        return MapPresentationAnchor(
          ((extent.physicalWidth + (padding.left - padding.right) * extent.scaleFactor) / 2)
            .toInt(),
          ((extent.physicalHeight + (padding.top - padding.bottom) * extent.scaleFactor) / 2)
            .toInt(),
        )
      }

    private fun requireConverter(): ViewConverterHandle {
      check(!closed) { "Frame projection has been closed" }
      return converter ?: map.viewConverterCreate(view).also { converter = it }
    }

    override fun screenLocation(position: Position): DpOffset = lock.withLock {
      requireConverter().pixelsForLatLngs(listOf(position.toLatLng())).single().toDpOffset()
    }

    override fun screenLocations(
      positions: List<Position>,
      checkOcclusion: BooleanArray?,
    ): List<DpOffset?> = lock.withLock {
      check(!closed) { "Frame projection has been closed" }
      if (positions.isEmpty()) return emptyList()
      projectBatch(
        converter = requireConverter(),
        positions = positions,
        checkOcclusion = checkOcclusion,
        globeRendering = globeRendering,
      )
    }

    override fun isOccluded(position: Position): Boolean = lock.withLock {
      check(!closed) { "Frame projection has been closed" }
      if (!globeRendering) return false
      requireConverter()
        .getLocationInfo(position.toLatLng(), ViewLocationInfoField.OCCLUDED)
        .occluded == true
    }

    override fun close() {
      val toClose = lock.withLock {
        closed = true
        converter.also { converter = null }
      }
      toClose?.close()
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
    val padding = renderedCameraPadding
    return MapPresentationAnchor(
      x =
        ((extent.physicalWidth + (padding.left - padding.right) * extent.scaleFactor) / 2.0)
          .toInt(),
      y =
        ((extent.physicalHeight + (padding.top - padding.bottom) * extent.scaleFactor) / 2.0)
          .toInt(),
    )
  }

  /** Read once on attachment, then whenever a camera event reports a newer generation. */
  fun refresh(map: MapHandle): Boolean {
    val next = map.getSnapshot()
    if (next.generation == snapshot?.generation) return false
    cachedConverter?.close()
    cachedConverter = null
    this.map = map
    snapshot = next
    geometry = next.viewportGeometry(appliedViewportInsets)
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
    cachedConverter?.close()
    cachedConverter = null
  }

  fun captureRenderPadding() {
    renderedCameraPadding = geometry.padding
  }

  fun setInsets(padding: DpPadding): Boolean = insets.set(padding)

  /** Main only. Returns the jump that moves a new map to [requested], if any. */
  fun prepareCamera(requested: CameraPosition?): CameraUpdate? {
    snapshot = null
    return insets.prepareCamera(requested)?.let {
      CameraUpdate(camera = it.toCameraOptions(appliedViewportInsets))
    }
  }

  fun cameraForAssignment(position: CameraPosition): CameraPosition =
    insets.cameraForAssignment(position, hasViewport)

  /** On main, with a usable viewport. Uses the camera cached by the event drain. */
  fun applyInsets(beforeChange: () -> Unit): CameraUpdate? =
    insets
      .apply(beforeChange) { camera }
      ?.let { CameraUpdate(camera = CameraOptions(padding = it.toEdgeInsets())) }

  fun getViewport(): Viewport? {
    if (!hasViewport || size == DpSize.Zero) return null
    cachedViewport?.let {
      return it
    }
    val currentSnapshot = snapshot
    val view = currentSnapshot?.view
    val projection = map?.let { m ->
      view?.let { v -> MapViewProjection(m, v, globeRendering = currentSnapshot.globeRendering) }
    }
    return Viewport(
        cameraPosition = camera,
        size = size,
        northDirection = geometry.northDirection,
        transformKey = view,
      )
      .withProjection(projection)
      .also { cachedViewport = it }
  }

  fun positionFromScreenLocation(offset: DpOffset): Position? =
    converter
      ?.latLngsForPixels(listOf(offset.toScreenPoint()), wrapped = false)
      ?.single()
      ?.toPosition()

  fun screenLocationFromPosition(position: Position): DpOffset? =
    converter?.pixelsForLatLngs(listOf(position.toLatLng()))?.single()?.toDpOffset()

  fun overlayScreenLocationFromPosition(position: Position): DpOffset? {
    presentationRevision.longValue
    val presented = presentedProjection
    if (presented != null) return presented.toScreen(presented.frame.screenLocation(position))
    return screenLocationFromPosition(position)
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
    val activeConverter = converter ?: return null
    if (positions.isEmpty()) return emptyList()
    return projectBatch(
      converter = activeConverter,
      positions = positions,
      checkOcclusion = checkOcclusion,
      globeRendering = snapshot?.globeRendering != false,
    )
  }

  fun overlayIsPositionOccluded(position: Position): Boolean {
    presentationRevision.longValue
    val presented = presentedProjection
    if (presented != null) return presented.frame.isOccluded(position)
    if (snapshot?.globeRendering == false) return false
    return converter
      ?.getLocationInfo(position.toLatLng(), ViewLocationInfoField.OCCLUDED)
      ?.occluded == true
  }
}

private fun projectBatch(
  converter: ViewConverterHandle,
  positions: List<Position>,
  checkOcclusion: BooleanArray?,
  globeRendering: Boolean,
): List<DpOffset?> {
  if (positions.isEmpty()) return emptyList()
  if (!globeRendering || checkOcclusion == null) {
    val latLngs = positions.map { it.toLatLng() }
    return converter.pixelsForLatLngs(latLngs).map { it.toDpOffset() }
  }
  val occluded = BooleanArray(positions.size)
  val visibleLatLngs = ArrayList<LatLng>(positions.size)
  for (index in positions.indices) {
    val latLng = positions[index].toLatLng()
    if (
      checkOcclusion[index] &&
        converter.getLocationInfo(latLng, ViewLocationInfoField.OCCLUDED).occluded == true
    ) {
      occluded[index] = true
    } else {
      visibleLatLngs.add(latLng)
    }
  }
  if (visibleLatLngs.isEmpty()) return List(positions.size) { null }
  val points = converter.pixelsForLatLngs(visibleLatLngs)
  var pointIndex = 0
  return List(positions.size) { index ->
    if (occluded[index]) null else points[pointIndex++].toDpOffset()
  }
}
