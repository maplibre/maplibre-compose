package org.maplibre.compose.source

import org.maplibre.spatialk.geojson.Polygon
import org.maplibre.spatialk.geojson.Position

/**
 * Four geographic corner coordinates defining a quadrilateral region, such as the bounds of an
 * image source or the visible map corners.
 */
public data class PositionQuad(
  val topLeft: Position,
  val topRight: Position,
  val bottomRight: Position,
  val bottomLeft: Position,
) {
  /** Converts this quadrilateral to a closed GeoJSON [Polygon]. */
  public fun toGeoJson(): Polygon =
    Polygon(listOf(listOf(topRight, topLeft, bottomLeft, bottomRight, topRight)))
}
