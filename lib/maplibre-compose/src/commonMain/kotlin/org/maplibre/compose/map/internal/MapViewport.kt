package org.maplibre.compose.map.internal

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.camera.Viewport
import org.maplibre.nativeffi.Camera
import org.maplibre.nativeffi.CameraOptions
import org.maplibre.nativeffi.CameraUpdate
import org.maplibre.nativeffi.EdgeInsets
import org.maplibre.nativeffi.LatLng
import org.maplibre.nativeffi.LogicalExtent
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapSnapshot
import org.maplibre.nativeffi.MapView
import org.maplibre.nativeffi.MapViewport as FfiMapViewport
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.ProjectionDefinition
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
  internal val liveConverter = LiveViewConverter()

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
    if (this.map === map && next.generation == snapshot?.generation) return false
    liveConverter.update(map, next)
    this.map = map
    snapshot = next
    geometry = next.viewportGeometry(appliedViewportInsets)
    cachedViewport = null
    return true
  }

  /** Drops the cached converter so the next query picks up fresh style or terrain state. */
  fun invalidateConverter() {
    liveConverter.invalidate()
  }

  /**
   * Disables converter reuse while terrain is active so queries always observe the latest rendered
   * DEM ground.
   */
  fun setTerrainActive(active: Boolean) {
    liveConverter.setTerrainActive(active)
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
    liveConverter.clear()
  }

  fun captureRenderPadding() {
    renderedCameraPadding = geometry.padding
  }

  fun setInsets(padding: DpPadding): Boolean = insets.set(padding)

  /** Main only. Returns the jump that moves a new map to [requested], if any. */
  fun prepareCamera(requested: CameraPosition?): CameraUpdate? {
    snapshot = null
    cachedViewport = null
    liveConverter.clear()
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
      view?.let { v ->
        MapViewProjection(
          map = m,
          view = v,
          globeRendering = currentSnapshot.globeRendering,
          liveConverter = liveConverter,
        )
      }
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

  fun positionFromScreenLocation(offset: DpOffset): Position? = liveConverter.withCurrent {
    it.latLngsForPixels(listOf(offset.toScreenPoint()), wrapped = false).single().toPosition()
  }

  fun screenLocationFromPosition(position: Position): DpOffset? = liveConverter.withCurrent {
    it.pixelsForLatLngs(listOf(position.toLatLng())).single().toDpOffset()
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
    return liveConverter.withCurrent { activeConverter ->
      projectBatch(
        converter = activeConverter,
        positions = positions,
        checkOcclusion = checkOcclusion,
        globeRendering = globeRendering,
      )
    }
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

/**
 * One reusable [ViewConverterHandle] for the map's latest snapshot, with lazy creation and in-place
 * camera updates.
 *
 * The converter stays unallocated until the first query and updates in place via
 * [ViewConverterHandle.setCamera] across camera-only refreshes. Any structural change (map handle,
 * extent, viewport configuration, projection, or globe rendering mode) or explicit [invalidate]
 * closes the cached handle so the next query creates a fresh one.
 *
 * Access to the live handle is serialized under [lock], so [MapViewProjection] for the current
 * viewport can borrow it safely from any thread without racing [update], [invalidate], or [clear].
 * Retained historical viewports see a different [MapView] reference and fall back to a short-lived
 * converter without contending on [lock].
 */
internal class LiveViewConverter {
  private val lock = reentrantLock()

  @Volatile private var currentView: MapView? = null
  @Volatile private var terrainActive: Boolean = false
  private var currentConfig: ConverterConfig? = null

  private var handle: ViewConverterHandle? = null
  private var handleConfig: ConverterConfig? = null
  private var handleCamera: Camera? = null

  private val createCount = atomic(0)
  private val setCameraCount = atomic(0)
  private val fallbackCount = atomic(0)

  /** Test seam: number of live handles created. */
  internal val createCountForTest: Int
    get() = createCount.value

  /** Test seam: number of in-place [ViewConverterHandle.setCamera] calls on the live handle. */
  internal val setCameraCountForTest: Int
    get() = setCameraCount.value

  /** Test seam: number of short-lived fallback handles created for non-current views. */
  internal val fallbackCountForTest: Int
    get() = fallbackCount.value

  /**
   * Records [snapshot] as current, closing the live handle only if its structural config changed.
   */
  fun update(map: MapHandle, snapshot: MapSnapshot) {
    val nextConfig = snapshot.converterConfig(map)
    val toClose = lock.withLock {
      currentView = snapshot.view
      currentConfig = nextConfig
      if (handleConfig != nextConfig) {
        handleConfig = null
        handleCamera = null
        handle.also { handle = null }
      } else {
        null
      }
    }
    toClose?.close()
  }

  /**
   * Controls whether terrain is active on the current style. While active, queries bypass the
   * cached handle so newly rendered DEM ground is observed immediately.
   */
  fun setTerrainActive(active: Boolean) {
    val toClose = lock.withLock {
      terrainActive = active
      if (active) {
        handleConfig = null
        handleCamera = null
        handle.also { handle = null }
      } else {
        null
      }
    }
    toClose?.close()
  }

  /**
   * Drops the cached handle while keeping the current view active, so the next query recreates it
   * against fresh map state such as style changes.
   */
  fun invalidate() {
    val toClose = lock.withLock {
      handleConfig = null
      handleCamera = null
      handle.also { handle = null }
    }
    toClose?.close()
  }

  /** Retires the current view and closes any cached handle. */
  fun clear() {
    val toClose = lock.withLock {
      currentView = null
      currentConfig = null
      terrainActive = false
      handleConfig = null
      handleCamera = null
      handle.also { handle = null }
    }
    toClose?.close()
  }

  /**
   * Runs [block] against the live handle for the latest snapshot, or returns null if unavailable.
   */
  fun <T> withCurrent(block: (ViewConverterHandle) -> T): T? {
    val bypass = lock.withLock {
      val view = currentView ?: return null
      val config = currentConfig ?: return null
      if (terrainActive) {
        config.map to view
      } else {
        val converter = acquireLocked(config, view) ?: return null
        return runWithConverterLocked(config.map, converter, block)
      }
    }
    return withShortLivedConverter(
      map = bypass.first,
      view = bypass.second,
      onCreate = { fallbackCount.incrementAndGet() },
      block = block,
    )
  }

  /**
   * Runs [block] for [view] on [map], borrowing the live handle when [view] is still current and
   * terrain is inactive, and falling back to a short-lived converter otherwise.
   */
  fun <T> withView(map: MapHandle, view: MapView, block: (ViewConverterHandle) -> T): T? {
    if (!terrainActive && currentView === view) {
      lock.withLock {
        val config = currentConfig
        if (!terrainActive && currentView === view && config != null && config.map === map) {
          val converter = acquireLocked(config, view) ?: return null
          return runWithConverterLocked(map, converter, block)
        }
      }
    }
    return withShortLivedConverter(
      map = map,
      view = view,
      onCreate = { fallbackCount.incrementAndGet() },
      block = block,
    )
  }

  private fun acquireLocked(config: ConverterConfig, view: MapView): ViewConverterHandle? {
    val map = config.map
    if (map.isClosed) {
      closeHandleLocked()
      return null
    }
    val existing = handle
    if (existing != null && !existing.isClosed && handleConfig == config) {
      if (handleCamera == view.camera) return existing
      // setCamera wraps longitude into the canonical world copy; recreate for unwrapped centers.
      val longitude = view.camera.center.longitude
      if (longitude > -180.0 && longitude < 180.0) {
        try {
          existing.setCamera(view.camera.toOptions())
          handleCamera = view.camera
          setCameraCount.incrementAndGet()
          return existing
        } catch (error: Throwable) {
          closeHandleLocked()
          if (map.isClosed && (error is IllegalStateException || error is MaplibreException)) {
            return null
          }
          throw error
        }
      }
    }
    closeHandleLocked()
    val created =
      try {
        map.viewConverterCreate(view)
      } catch (error: Throwable) {
        if (map.isClosed && (error is IllegalStateException || error is MaplibreException)) {
          return null
        }
        throw error
      }
    handle = created
    handleConfig = config
    handleCamera = view.camera
    createCount.incrementAndGet()
    return created
  }

  private inline fun <T> runWithConverterLocked(
    map: MapHandle,
    converter: ViewConverterHandle,
    block: (ViewConverterHandle) -> T,
  ): T? =
    try {
      block(converter)
    } catch (error: Throwable) {
      if (map.isClosed && (error is IllegalStateException || error is MaplibreException)) {
        closeHandleLocked()
        null
      } else {
        throw error
      }
    }

  private fun closeHandleLocked() {
    val old = handle.also { handle = null }
    handleConfig = null
    handleCamera = null
    old?.close()
  }

  private data class ConverterConfig(
    val map: MapHandle,
    val extent: LogicalExtent,
    val viewport: FfiMapViewport,
    val projection: ProjectionDefinition,
    val globeRendering: Boolean,
  )

  private companion object {
    fun MapSnapshot.converterConfig(map: MapHandle): ConverterConfig =
      ConverterConfig(
        map = map,
        extent = view.extent,
        viewport = view.viewport,
        projection = view.projection,
        globeRendering = globeRendering,
      )
  }
}
