package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.TransformOrigin
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import org.maplibre.spatialk.geojson.Position

/**
 * The camera's center, orientation, zoom, and screen-space framing.
 *
 * @property center Geographic position at the center of the camera's visible area. Its longitude
 *   also says which copy of the world the camera is in, so it can fall outside -180 to 180, for
 *   example after the user pans across the antimeridian. The camera keeps the longitude it is
 *   given, so reading the camera and setting it back doesn't move the map.
 * @property zoom Zoom level at center. A value in the range of `[0 .. 25.5]`
 * @property bearing Direction that the camera is pointing in, in degrees clockwise from north.
 * @property pitch The camera angle, in degrees, from the nadir (directly down). The map keeps it
 *   within the pitch limits of its
 *   [CameraConstraints][org.maplibre.compose.camera.CameraConstraints].
 * @property focus Where [center] appears in the map's visible area, the map less its viewport
 *   insets, as fractions of the area's width and height: [TransformOrigin.Center] is its middle,
 *   and `TransformOrigin(0.5f, 0.75f)` is three quarters of the way down, as a navigation app shows
 *   the user's location. Both fractions are in `0..1`. Camera animations animate the focus like the
 *   bearing.
 * @throws IllegalArgumentException if a fraction of [focus] is outside `0..1`.
 */
@Immutable
@Serializable
@OptIn(ExperimentalSerializationApi::class)
public data class CameraPosition(
  @JsonNames("target") public val center: Position = Position(0.0, 0.0),
  public val zoom: Double = 1.0,
  public val bearing: Double = 0.0,
  public val pitch: Double = 0.0,
  @Serializable(with = CameraFocusSerializer::class)
  public val focus: TransformOrigin = TransformOrigin.Center,
) {
  init {
    requireFocusInside(focus)
  }

  /** Targets every property, including properties equal to the current camera value. */
  public fun toCameraUpdate(): CameraUpdate = CameraUpdate(center, zoom, bearing, pitch, focus)
}
