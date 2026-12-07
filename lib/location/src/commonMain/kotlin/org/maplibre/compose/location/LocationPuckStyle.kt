package org.maplibre.compose.location

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How [BasicLocationPuckLayer] draws a location. The puck draws every part as a shape, so it needs
 * no images and stays sharp at any density. Sizes of zero hide their part.
 *
 * The parts draw from the bottom up: the accuracy circle, the bearing's accuracy sector, the
 * shadow, the bearing arrow, and the puck. Every part lies on the ground, so pitch foreshortens it.
 *
 * The constructor throws [IllegalArgumentException] unless every size is finite and not negative,
 * and [perspectiveCompensation] is in `[0, 1]`.
 *
 * @property radius The radius of the puck's fill.
 * @property color The puck's fill.
 * @property borderWidth The width of the puck's border, outside its fill.
 * @property borderColor The puck's border.
 * @property shadowRadius The radius of a soft shadow under the puck.
 * @property shadowColor The shadow's color.
 * @property bearingRadius How far the bearing arrow reaches from the location.
 * @property bearingArrowColor The bearing arrow's color.
 * @property bearingAccuracyRadius The radius of the bearing's accuracy sector, which fades outward.
 * @property bearingAccuracyColor The sector's color at the location.
 * @property accuracyColor The fill of the horizontal accuracy circle.
 * @property accuracyBorderWidth The width of the accuracy circle's border.
 * @property accuracyBorderColor The accuracy circle's border.
 * @property perspectiveCompensation From 0, where the puck shrinks with distance as the map does,
 *   to 1, where it keeps its size on the screen.
 * @property tiltDisplacement Under pitch, how far the puck and the arrow lift up the screen and the
 *   shadow drops, in dp per radian of pitch.
 */
@Immutable
public data class LocationPuckStyle(
  val radius: Dp = 8.dp,
  val color: Color = PuckBlue,
  val borderWidth: Dp = 2.dp,
  val borderColor: Color = Color.White,
  val shadowRadius: Dp = 0.dp,
  val shadowColor: Color = Color.Black.copy(alpha = 0.25f),
  val bearingRadius: Dp = 18.dp,
  val bearingArrowColor: Color = Color.White,
  val bearingAccuracyRadius: Dp = 64.dp,
  val bearingAccuracyColor: Color = PuckBlue.copy(alpha = 0.3f),
  val accuracyColor: Color = PuckBlue.copy(alpha = 0.15f),
  val accuracyBorderWidth: Dp = 0.dp,
  val accuracyBorderColor: Color = PuckBlue.copy(alpha = 0.4f),
  val perspectiveCompensation: Float = 0.85f,
  val tiltDisplacement: Dp = 0.dp,
) {
  init {
    for ((name, size) in
      listOf(
        "radius" to radius,
        "borderWidth" to borderWidth,
        "shadowRadius" to shadowRadius,
        "bearingRadius" to bearingRadius,
        "bearingAccuracyRadius" to bearingAccuracyRadius,
        "accuracyBorderWidth" to accuracyBorderWidth,
        "tiltDisplacement" to tiltDisplacement,
      )) {
      require(size.value.isFinite() && size.value >= 0f) {
        "$name must be finite and not negative, was $size"
      }
    }
    require(perspectiveCompensation in 0f..1f) {
      "perspectiveCompensation must be in [0, 1], was $perspectiveCompensation"
    }
  }

  public companion object {
    /** The puck's own defaults. */
    public val Standard: LocationPuckStyle = LocationPuckStyle()
  }
}

/** The puck's blue, rgb(43, 138, 240). */
private val PuckBlue = Color(red = 43, green = 138, blue = 240)
