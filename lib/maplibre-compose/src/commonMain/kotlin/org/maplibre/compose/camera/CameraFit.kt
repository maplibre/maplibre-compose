package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.TransformOrigin
import org.maplibre.spatialk.geojson.Position

/**
 * How a camera fits an area: its orientation, where its center appears, and the room to leave
 * around the area.
 *
 * The area fits inside a frame: the map's visible area, the map less its viewport insets, less
 * [margin]. The fitted camera's center appears at its [focus] in the visible area. On a flat map,
 * the area's picture is centered on that point, so with the focus in the middle of the frame the
 * area fills the frame, and with the focus elsewhere the area reaches the frame's edge on the
 * nearer side.
 *
 * @property bearing Direction that the camera points in, in degrees clockwise from north.
 * @property pitch Camera angle in degrees from directly down.
 * @property focus Where the fitted camera's center appears in the visible area, as in
 *   [CameraPosition.focus]. Null keeps the current camera's focus.
 * @property margin Room to leave between the area and each edge of the visible area. It doesn't
 *   move the camera's center: to center the area in a frame off the middle of the visible area, set
 *   [focus] to the frame's middle, such as with [Viewport.focusFor].
 * @property center The fitted camera's center, which the area fits around, as a navigation camera
 *   keeps the user's location in place while the route ahead stays in view. Null picks the center
 *   that puts the middle of the area at [focus].
 */
@Immutable
public data class CameraFit(
  public val bearing: Double = 0.0,
  public val pitch: Double = 0.0,
  public val focus: TransformOrigin? = null,
  public val margin: DpPadding = DpPadding.Zero,
  public val center: Position? = null,
) {
  init {
    focus?.let(::requireFocusInside)
  }
}
