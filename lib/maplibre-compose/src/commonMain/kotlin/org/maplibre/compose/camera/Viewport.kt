package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Length

/**
 * One transform of the map: its camera, size, insets, and the queries that project between
 * geographic positions and screen offsets in it.
 *
 * Read the current instance from [org.maplibre.compose.map.MapState.viewport], which is null until
 * the map is presented at a nonzero size. The map publishes a new immutable instance when it
 * applies a new camera, size, or insets, and draws that transform in its next frame, so the screen
 * can lag the newest instance by a frame. Every property and method of one instance answers for the
 * transform it describes, even after the camera has moved on, so read `viewport` again for the
 * latest one. One exception: on a map with terrain, projection queries ([visibleBounds],
 * [visibleRegion], [screenLocationFromPosition], [positionFromScreenLocation], and
 * [terrainElevation]) read the elevation data that the map has loaded, so their results can change
 * as elevation tiles load.
 */
@Immutable
public data class Viewport
internal constructor(
  /** The camera of this transform. */
  public val cameraPosition: CameraPosition,

  /** The size of the map composable in this transform. */
  public val size: DpSize,

  /**
   * Where true geographic North points on screen at the camera's center, ignoring pitch
   * perspective.
   */
  public val northDirection: NorthDirection = NorthDirection.Angle(-cameraPosition.bearing),

  /**
   * The viewport insets applied to this transform, resolved from
   * [org.maplibre.compose.map.MaplibreMap]'s `viewportInsets`.
   */
  public val insets: DpPadding = DpPadding.Zero,

  /** Cheap transform identity (projection + frustum) so projection-only changes break equality. */
  internal val transformKey: Any? = null,
) {
  // Outside the constructor, so equality, copy, and componentN ignore it. A copy describes a
  // different transform, so it starts without one.
  internal var projection: ViewportProjection? = null
    private set

  internal fun withProjection(projection: ViewportProjection?): Viewport = also {
    this.projection = projection
  }

  /**
   * The smallest north-aligned bounds that contain the currently visible area.
   *
   * These bounds can include areas outside [visibleRegion] when the map is rotated or pitched.
   * Returns null for a viewport that did not come from the map, or once the map is released.
   */
  public fun visibleBounds(): VisibleBounds? = projection?.visibleBounds(size)

  /**
   * The polygon formed by the map composable's four corners. Camera pitch makes it a trapezoid
   * instead of a rectangle.
   *
   * Returns null for a viewport that did not come from the map, or once the map is released.
   */
  public fun visibleRegion(): VisibleRegion? = projection?.visibleRegion(size)

  /**
   * Meters per dp at the camera's center position.
   *
   * Returns null for a viewport that did not come from the map, or once the map is released.
   */
  public fun metersPerDpAtCenter(): Double? =
    projection?.metersPerDpAtLatitude(cameraPosition.center.latitude)

  /**
   * Projects [position] into a logical-pixel offset from the top left of the map, as this
   * viewport's transform places it, even after the camera has moved on.
   *
   * Longitudes equivalent modulo 360° project onto the world copy nearest the camera center. On a
   * globe, a coordinate on the far side still gets an offset; use [isPositionOccluded] to check
   * whether the globe hides it. Returns null for a position behind the camera, which a pitched map
   * can have and which no offset describes, for a viewport that did not come from the map, or once
   * the map is released.
   */
  public fun screenLocationFromPosition(position: Position): DpOffset? =
    projection?.project(position)?.takeIf { it.isInFront }?.offset

  /**
   * Unprojects a logical-pixel [offset] from the top left of the map into a geographic position, as
   * this viewport's transform places it, even after the camera has moved on.
   *
   * Longitude preserves the visible world copy and may extend past ±180°. Returns null for a
   * viewport that did not come from the map, or once the map is released.
   */
  public fun positionFromScreenLocation(offset: DpOffset): Position? =
    projection?.positionFromScreenLocation(offset)

  /**
   * The ground distance that one dp covers at [latitude] in this viewport's transform. Returns null
   * for a viewport that did not come from the map, or once the map is released.
   */
  public fun metersPerDpAtLatitude(latitude: Double): Double? =
    projection?.metersPerDpAtLatitude(latitude)

  /**
   * Whether the globe hides [position] on its far side from the camera in this viewport's
   * transform.
   *
   * Returns false on planar projections, for a viewport that did not come from the map, or once the
   * map is released.
   */
  public fun isPositionOccluded(position: Position): Boolean =
    projection?.project(position)?.isOccluded == true

  /**
   * Height of the terrain that the map drew at [position], above sea level with terrain
   * exaggeration applied.
   *
   * Returns null when the map drew no terrain at [position], for a viewport that did not come from
   * the map, or once the map is released.
   */
  public fun terrainElevation(position: Position): Length? = projection?.terrainElevation(position)

  /**
   * Where true geographic North points on screen at [position], ignoring pitch perspective.
   *
   * Returns null for a viewport that did not come from the map, or once the map is released.
   */
  public fun northDirectionAt(position: Position): NorthDirection? =
    projection?.northDirectionAt(position)

  /**
   * Computes the camera bearing (in degrees clockwise in `(-180, 180]`) that aligns geographic
   * [heading] (in degrees clockwise from north) with the map's up axis at [position] (or the
   * camera's center when [position] is null), when centered there on a globe or anywhere on flat
   * projections.
   *
   * Pass `0.0` to align true North with map-up (for example, when resetting a compass), or a course
   * heading for heading-up navigation. Returns null on non-geographic projections, at either pole,
   * outside the projection's domain, for a viewport that did not come from the map, or once the map
   * is released.
   */
  public fun bearingForHeading(heading: Double, position: Position? = null): Double? =
    projection?.bearingForHeading(heading, position)

  /**
   * Returns the [CameraPosition.focus] that places the camera's center in the middle of the visible
   * area inset by [margin], matching [CameraFit.margin].
   *
   * Returns null when [insets] and [margin] leave no positive area on the map.
   *
   * @throws IllegalArgumentException if any edge of [margin] is negative or not finite.
   * @see CameraFit.focus
   * @see CameraUpdate.focus
   */
  public fun focusFor(margin: DpPadding): TransformOrigin? {
    require(
      margin.left.value.isFinite() &&
        margin.left >= 0.dp &&
        margin.top.value.isFinite() &&
        margin.top >= 0.dp &&
        margin.right.value.isFinite() &&
        margin.right >= 0.dp &&
        margin.bottom.value.isFinite() &&
        margin.bottom >= 0.dp,
    ) {
      "Margin edges must be finite and nonnegative, was $margin"
    }
    val visibleWidth = size.width - insets.left - insets.right
    val visibleHeight = size.height - insets.top - insets.bottom
    if (!(visibleWidth > 0.dp && visibleHeight > 0.dp)) return null
    val frameWidth = visibleWidth - margin.left - margin.right
    val frameHeight = visibleHeight - margin.top - margin.bottom
    if (!(frameWidth > 0.dp && frameHeight > 0.dp)) return null
    val x = ((margin.left + frameWidth / 2f) / visibleWidth).coerceIn(0f, 1f)
    val y = ((margin.top + frameHeight / 2f) / visibleHeight).coerceIn(0f, 1f)
    return TransformOrigin(x, y)
  }

  /**
   * Returns the [CameraPosition.focus] that places the camera's center at [offset], in dp from the
   * top-left corner of the map.
   *
   * Returns null when [insets] leave no positive visible area on the map, or when [offset] falls
   * outside the visible area.
   *
   * @throws IllegalArgumentException if [offset] is unspecified or has a non-finite coordinate.
   * @see CameraPosition.focus
   * @see CameraUpdate.focus
   */
  public fun focusFor(offset: DpOffset): TransformOrigin? {
    require(offset.x.value.isFinite() && offset.y.value.isFinite()) {
      "Offset coordinates must be finite, was $offset"
    }
    val visibleWidth = size.width - insets.left - insets.right
    val visibleHeight = size.height - insets.top - insets.bottom
    if (!(visibleWidth > 0.dp && visibleHeight > 0.dp)) return null
    val x = (offset.x - insets.left) / visibleWidth
    val y = (offset.y - insets.top) / visibleHeight
    if (!x.isFinite() || !y.isFinite() || x !in 0f..1f || y !in 0f..1f) return null
    return TransformOrigin(x, y)
  }
}

/**
 * Where a position falls on the screen.
 *
 * @property offset Where the position draws when it [isDrawn]. Behind the camera, this is the
 *   position's mirror image through the camera, so the position lies in the direction away from it.
 *   It is not finite for a position level with the camera.
 * @property isInFront Whether the position lies in front of the camera.
 * @property isOccluded Whether the globe hides the position from the camera.
 */
internal data class ProjectedPosition(
  val offset: DpOffset,
  val isInFront: Boolean = true,
  val isOccluded: Boolean = false,
) {
  val isDrawn: Boolean
    get() = isInFront && !isOccluded
}

/** The projection of one transform, independent of later camera changes. */
internal interface ViewportProjection {
  fun visibleBounds(size: DpSize): VisibleBounds? = null

  fun visibleRegion(size: DpSize): VisibleRegion? = null

  fun project(position: Position): ProjectedPosition?

  fun positionFromScreenLocation(offset: DpOffset): Position?

  fun metersPerDpAtLatitude(latitude: Double): Double?

  fun terrainElevation(position: Position): Length? = null

  fun northDirectionAt(position: Position): NorthDirection? = null

  fun bearingForHeading(heading: Double, position: Position?): Double? = null
}
