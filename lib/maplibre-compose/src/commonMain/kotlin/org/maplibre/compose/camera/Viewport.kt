package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import org.maplibre.spatialk.geojson.Position

/**
 * One transform of the map: its camera, size, visible area, and the conversions between geographic
 * positions and screen offsets in it.
 *
 * Read the current instance from [org.maplibre.compose.map.MapState.viewport], which is null until
 * the map is presented at a nonzero size. The map publishes a new immutable instance when it
 * applies a new camera or size, and draws that transform in its next frame, so the screen can lag
 * the newest instance by a frame. Every property and method of one instance answers for the
 * transform it describes, even after the camera has moved on, so read `viewport` again for the
 * latest one. One exception: on a map with terrain, the conversions between positions and screen
 * offsets read the elevation data that the map has loaded, so their results can change as elevation
 * tiles load.
 *
 * The map projects [visibleBounds], [visibleRegion], and [metersPerDpAtCenter] the first time you
 * read one of them, so reading them costs a projection, and a viewport that nobody reads costs
 * none. Read them before the map is released: afterwards, a viewport that was never read reports
 * empty bounds. Two viewports are equal when they have the same [cameraPosition] and [size].
 */
@Immutable
public class Viewport
internal constructor(
  /** The camera of this transform. */
  public val cameraPosition: CameraPosition,

  /** The size of the map composable in this transform. */
  public val size: DpSize,
  area: () -> ViewportArea,
) {
  internal constructor(
    cameraPosition: CameraPosition,
    size: DpSize,
    visibleBounds: VisibleBounds,
    visibleRegion: VisibleRegion,
    metersPerDpAtCenter: Double,
  ) : this(
    cameraPosition,
    size,
    { ViewportArea(visibleBounds, visibleRegion, metersPerDpAtCenter) },
  )

  // Projecting the corners takes native calls, and the map publishes a viewport for every frame
  // that moves the camera.
  private val area by lazy(area)

  /**
   * The smallest bounds that contain the currently visible area.
   *
   * These north-aligned bounds can include areas outside [visibleRegion] when the map is rotated or
   * pitched.
   */
  public val visibleBounds: VisibleBounds
    get() = area.visibleBounds

  /**
   * The polygon formed by the map composable's four corners. Camera pitch makes it a trapezoid
   * instead of a rectangle.
   */
  public val visibleRegion: VisibleRegion
    get() = area.visibleRegion

  /** Meters per dp at the camera's center position. */
  public val metersPerDpAtCenter: Double
    get() = area.metersPerDpAtCenter

  internal var projection: ViewportProjection? = null
    private set

  internal fun withProjection(projection: ViewportProjection?): Viewport = also {
    this.projection = projection
  }

  override fun equals(other: Any?): Boolean =
    other is Viewport && cameraPosition == other.cameraPosition && size == other.size

  override fun hashCode(): Int = 31 * cameraPosition.hashCode() + size.hashCode()

  override fun toString(): String = "Viewport(cameraPosition=$cameraPosition, size=$size)"

  /**
   * Projects [position] into a logical-pixel offset from the top left of the map, as this
   * viewport's transform places it, even after the camera has moved on.
   *
   * Longitudes equivalent modulo 360° project onto the world copy nearest the camera center.
   * Returns null for a viewport that did not come from the map, or once the map is released.
   */
  public fun screenLocationFromPosition(position: Position): DpOffset? =
    projection?.screenLocationFromPosition(position)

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
}

/** The area that one transform shows. */
internal class ViewportArea(
  val visibleBounds: VisibleBounds,
  val visibleRegion: VisibleRegion,
  val metersPerDpAtCenter: Double,
)

/** The projection of one transform, independent of later camera changes. */
internal interface ViewportProjection {
  fun screenLocationFromPosition(position: Position): DpOffset?

  fun positionFromScreenLocation(offset: DpOffset): Position?

  fun metersPerDpAtLatitude(latitude: Double): Double?
}
