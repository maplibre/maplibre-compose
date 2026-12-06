package org.maplibre.compose.map.internal

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.ViewportArea
import org.maplibre.compose.camera.ViewportProjection
import org.maplibre.compose.camera.VisibleBounds
import org.maplibre.compose.camera.VisibleRegion
import org.maplibre.compose.map.extent
import org.maplibre.nativeffi.EdgeInsets
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapProjectionHandle
import org.maplibre.nativeffi.MapSnapshot
import org.maplibre.nativeffi.MapView
import org.maplibre.nativeffi.ScreenPoint
import org.maplibre.spatialk.geojson.Position

/** The applied camera and the size it renders at, read from one map transform. */
internal data class MapViewportGeometry(
  val camera: CameraPosition,
  val padding: EdgeInsets,
  val size: DpSize,
)

/** The camera and size that one published map snapshot describes. */
internal fun MapSnapshot.viewportGeometry(viewportInsets: EdgeInsets): MapViewportGeometry =
  MapViewportGeometry(
    camera = view.camera.toCameraPosition(viewportInsets),
    padding = view.camera.padding,
    size = DpSize(view.extent.width.toInt().dp, view.extent.height.toInt().dp),
  )

/** The area a frozen transform renders, derived from its corners. */
internal class MapViewportExtents(corners: List<Position>) {
  val region: VisibleRegion =
    VisibleRegion(
      farLeft = corners[0],
      farRight = corners[1],
      nearLeft = corners[2],
      nearRight = corners[3],
    )

  val bounds: VisibleBounds =
    VisibleBounds(
      southwest =
        Position(
          longitude = corners.minOf { it.longitude },
          latitude = corners.minOf { it.latitude },
        ),
      northeast =
        Position(
          longitude = corners.maxOf { it.longitude },
          latitude = corners.maxOf { it.latitude },
        ),
    )
}

/** Answers reads made before the map has projected anything. */
internal val EmptyCorners: List<Position> = List(4) { Position(0.0, 0.0) }

/**
 * The map's corners as positions, ordered top-left, top-right, bottom-left, bottom-right.
 *
 * The projection freezes its transform when it is created, so this answers for that transform on
 * any thread that holds the projection open.
 */
internal fun unprojectedCorners(
  projection: MapProjectionHandle,
  size: DpSize,
): List<Position> {
  val width = size.width.value.toDouble()
  val height = size.height.value.toDouble()
  return listOf(
      ScreenPoint(0.0, 0.0),
      ScreenPoint(width, 0.0),
      ScreenPoint(0.0, height),
      ScreenPoint(width, height),
    )
    .map { projection.latLngForPixelUnwrapped(it).toPosition() }
}

/**
 * Projects for one [view] of [map]. A view is plain data, so this holds no native resource and
 * stays valid after the map moves; each call opens a short-lived projection, which converts over
 * the terrain that the map has loaded by then. Once [map] is released, every call returns null.
 */
internal class MapViewProjection(private val map: MapHandle, private val view: MapView) :
  ViewportProjection {
  override fun screenLocationFromPosition(position: Position): DpOffset? = project {
    it.pixelForLatLng(position.toLatLng()).toDpOffset()
  }

  override fun positionFromScreenLocation(offset: DpOffset): Position? = project {
    it.latLngForPixelUnwrapped(offset.toScreenPoint()).toPosition()
  }

  override fun metersPerDpAtLatitude(latitude: Double): Double? = project {
    it.metersPerPixelAtLatitude(latitude.coerceIn(-90.0, 90.0))
  }

  /** The corners and scale of this view at [size], with one projection. */
  fun area(size: DpSize, centerLatitude: Double): ViewportArea? = project {
    val extents = MapViewportExtents(unprojectedCorners(it, size))
    ViewportArea(
      extents.bounds,
      extents.region,
      it.metersPerPixelAtLatitude(centerLatitude.coerceIn(-90.0, 90.0)),
    )
  }

  private inline fun <T> project(block: (MapProjectionHandle) -> T): T? {
    if (map.isClosed) return null
    val projection =
      try {
        map.projectionCreate(view)
      } catch (error: IllegalStateException) {
        // The map was released after the check.
        if (map.isClosed) return null
        throw error
      }
    return projection.use(block)
  }
}
