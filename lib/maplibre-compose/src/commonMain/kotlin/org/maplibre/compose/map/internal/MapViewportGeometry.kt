package org.maplibre.compose.map.internal

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.NorthDirection
import org.maplibre.compose.camera.ViewportProjection
import org.maplibre.compose.camera.VisibleBounds
import org.maplibre.compose.camera.VisibleRegion
import org.maplibre.nativeffi.EdgeInsets
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapSnapshot
import org.maplibre.nativeffi.MapView
import org.maplibre.nativeffi.ScreenPoint
import org.maplibre.nativeffi.ViewConverterHandle
import org.maplibre.nativeffi.ViewLocationInfoField
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.Length
import org.maplibre.spatialk.units.extensions.inDegrees
import org.maplibre.spatialk.units.extensions.meters

/** The applied camera and the size it renders at, read from one map transform. */
internal data class MapViewportGeometry(
  val camera: CameraPosition,
  val padding: EdgeInsets,
  val size: DpSize,
  val northDirection: NorthDirection = NorthDirection.Angle(-camera.bearing),
)

/** The camera and size that one published map snapshot describes. */
internal fun MapSnapshot.viewportGeometry(viewportInsets: EdgeInsets): MapViewportGeometry =
  MapViewportGeometry(
    camera = view.camera.toCameraPosition(viewportInsets),
    padding = view.camera.padding,
    size = DpSize(view.extent.width.toInt().dp, view.extent.height.toInt().dp),
    northDirection = northDirection.toNorthDirection(),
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
 * The converter freezes its transform when it is created, so this answers for that transform on any
 * thread that holds the converter open.
 */
internal fun unprojectedCorners(
  converter: ViewConverterHandle,
  size: DpSize,
): List<Position> {
  val width = size.width.value.toDouble()
  val height = size.height.value.toDouble()
  return converter
    .latLngsForPixels(
      listOf(
        ScreenPoint(0.0, 0.0),
        ScreenPoint(width, 0.0),
        ScreenPoint(0.0, height),
        ScreenPoint(width, height),
      ),
      wrapped = false,
    )
    .map { it.toPosition() }
}

/**
 * Projects for one [view] of [map]. A view is plain data, so this holds no native resource and
 * stays valid after the map moves; each call opens a short-lived converter, which converts over the
 * terrain that the map has loaded by then. Once [map] is released, every call returns null.
 */
internal class MapViewProjection(private val map: MapHandle, private val view: MapView) :
  ViewportProjection {
  override fun screenLocationFromPosition(position: Position): DpOffset? = convert {
    it.pixelsForLatLngs(listOf(position.toLatLng())).single().toDpOffset()
  }

  override fun positionFromScreenLocation(offset: DpOffset): Position? = convert {
    it.latLngsForPixels(listOf(offset.toScreenPoint()), wrapped = false).single().toPosition()
  }

  override fun metersPerDpAtLatitude(latitude: Double): Double? = convert {
    val centerLongitude = it.getCamera().camera.center.longitude
    it
      .getLocationInfo(
        coordinate =
          Position(longitude = centerLongitude, latitude = latitude.coerceIn(-90.0, 90.0))
            .toLatLng(),
        fields = ViewLocationInfoField.METERS_PER_PIXEL,
      )
      .metersPerPixel
  }

  override fun isPositionOccluded(position: Position): Boolean? = convert {
    it
      .getLocationInfo(
        coordinate = position.toLatLng(),
        fields = ViewLocationInfoField.OCCLUDED,
      )
      .occluded
  }

  override fun terrainElevation(position: Position): Length? = convert {
    it
      .getLocationInfo(
        coordinate = position.toLatLng(),
        fields = ViewLocationInfoField.TERRAIN_ELEVATION,
      )
      .elevationMeters
      ?.meters
  }

  override fun northDirectionAt(position: Position): NorthDirection? = convert {
    it
      .getLocationInfo(
        coordinate = position.toLatLng(),
        fields = ViewLocationInfoField.NORTH_DIRECTION,
      )
      .northDirection
      ?.toNorthDirection()
  }

  override fun bearingForHeading(heading: Bearing, position: Position?): Double? = convert {
    val result = it.getBearingForHeading(position?.toLatLng(), (heading - Bearing.North).inDegrees)
    if (result.hasBearing) result.bearing else null
  }

  private inline fun <T> convert(block: (ViewConverterHandle) -> T): T? {
    if (map.isClosed) return null
    val converter =
      try {
        map.viewConverterCreate(view)
      } catch (error: IllegalStateException) {
        // The map was released after the check.
        if (map.isClosed) return null
        throw error
      }
    return converter.use(block)
  }
}
