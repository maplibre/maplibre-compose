package org.maplibre.compose.map.internal

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.concurrent.Volatile
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.NorthDirection
import org.maplibre.compose.camera.ProjectedPosition
import org.maplibre.compose.camera.ViewportProjection
import org.maplibre.compose.camera.VisibleBounds
import org.maplibre.compose.camera.VisibleRegion
import org.maplibre.nativeffi.EdgeInsets
import org.maplibre.nativeffi.LatLng
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapSnapshot
import org.maplibre.nativeffi.MapView
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.ScreenPoint
import org.maplibre.nativeffi.ViewLocationInfoField
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Length
import org.maplibre.spatialk.units.extensions.meters

/** The applied camera, the map's viewport insets, and the size it renders at, from one view. */
internal data class MapViewportGeometry(
  val camera: CameraPosition,
  val insets: EdgeInsets,
  val size: DpSize,
  val northDirection: NorthDirection = NorthDirection.Angle(-camera.bearing),
)

/** The camera, insets, and size that one published map snapshot describes. */
internal fun MapSnapshot.viewportGeometry(): MapViewportGeometry =
  MapViewportGeometry(
    camera = view.camera.toCameraPosition(),
    insets = view.viewport.padding,
    size = DpSize(view.extent.width.toInt().dp, view.extent.height.toInt().dp),
    northDirection = northDirection.toNorthDirection(),
  )

/**
 * The physical pixel of this extent where a camera focused at ([focusX], [focusY]) of the visible
 * area draws its center, inside the viewport [insets].
 */
internal fun MapExtent.presentationAnchor(
  insets: EdgeInsets,
  focusX: Double,
  focusY: Double,
): MapPresentationAnchor {
  val left = insets.left * scaleFactor
  val top = insets.top * scaleFactor
  val width = physicalWidth - left - insets.right * scaleFactor
  val height = physicalHeight - top - insets.bottom * scaleFactor
  return MapPresentationAnchor(
    x = (left + focusX * width).toInt(),
    y = (top + focusY * height).toInt(),
  )
}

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

/**
 * The map's corners in [view] as positions, ordered top-left, top-right, bottom-left, bottom-right.
 */
internal fun MapHandle.unprojectedCorners(view: MapView, size: DpSize): List<Position> {
  val width = size.width.value.toDouble()
  val height = size.height.value.toDouble()
  return latLngsForPixels(
      view = view,
      points =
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
 * stays valid after the map moves; it converts over the terrain that the map has drawn by the time
 * of each call. Once [map] is released, every call returns null.
 */
internal class MapViewProjection(
  private val map: MapHandle,
  private val view: MapView,
) : ViewportProjection {
  @Volatile private var cachedCenterMetersPerDp: Double = Double.NaN

  override fun visibleBounds(size: DpSize): VisibleBounds? = map.convertOrNull {
    MapViewportExtents(unprojectedCorners(view, size)).bounds
  }

  override fun visibleRegion(size: DpSize): VisibleRegion? = map.convertOrNull {
    MapViewportExtents(unprojectedCorners(view, size)).region
  }

  override fun project(position: Position): ProjectedPosition? = map.convertOrNull {
    project(view, listOf(position)).single()
  }

  override fun positionFromScreenLocation(offset: DpOffset): Position? = map.convertOrNull {
    latLngsForPixels(view, listOf(offset.toScreenPoint()), wrapped = false).single().toPosition()
  }

  override fun metersPerDpAtLatitude(latitude: Double): Double? {
    if (map.isClosed) return null
    val isCenter = latitude == view.camera.center.latitude
    if (isCenter) {
      val cached = cachedCenterMetersPerDp
      if (!cached.isNaN()) return cached
    }
    val result = map.convertOrNull {
      val coordinate =
        if (isCenter) null
        else
          LatLng(
            latitude = latitude.coerceIn(-90.0, 90.0),
            longitude = view.camera.center.longitude,
          )
      getLocationInfo(view, coordinate, ViewLocationInfoField.METERS_PER_PIXEL).metersPerPixel
    }
    if (isCenter && result != null) cachedCenterMetersPerDp = result
    return result
  }

  override fun terrainElevation(position: Position): Length? = map.convertOrNull {
    getLocationInfo(view, position.toLatLng(), ViewLocationInfoField.TERRAIN_ELEVATION)
      .elevationMeters
      ?.meters
  }

  override fun northDirectionAt(position: Position): NorthDirection? = map.convertOrNull {
    getLocationInfo(view, position.toLatLng(), ViewLocationInfoField.NORTH_DIRECTION)
      .northDirection
      ?.toNorthDirection()
  }

  override fun bearingForHeading(heading: Double, position: Position?): Double? =
    map.convertOrNull {
      val result = getBearingForHeading(view, position?.toLatLng(), heading)
      if (result.hasBearing) result.bearing else null
    }
}

/** Projects [positions] through [view] in one native call. */
internal fun MapHandle.project(view: MapView, positions: List<Position>): List<ProjectedPosition> =
  if (positions.isEmpty()) emptyList()
  else pixelsForLatLngs(view, positions.map { it.toLatLng() }).map { it.toProjectedPosition() }

/**
 * Runs [block] on this map, or returns null once the map is released, including when it is released
 * while [block] runs.
 */
internal inline fun <T> MapHandle.convertOrNull(block: MapHandle.() -> T): T? {
  if (isClosed) return null
  return try {
    block()
  } catch (error: Throwable) {
    if (isClosed && (error is IllegalStateException || error is MaplibreException)) null
    else throw error
  }
}
