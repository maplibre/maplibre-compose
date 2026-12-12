package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable
import org.maplibre.compose.map.MapOptionsDsl
import org.maplibre.spatialk.geojson.BoundingBox

/**
 * Limits the camera position that the map can display, and how gestures behave against those limits
 * and on a globe.
 *
 * The map applies these limits to gestures and camera commands. A command that targets a camera
 * outside the limits moves the camera only as far as the limits allow. When new limits exclude the
 * current camera, the map moves the camera inside them.
 *
 * [Standard] matches the engine defaults: zoom `0..20`, a zoom-curved pitch ceiling
 * ([PitchLimit.Standard]), north-up bearing lock below zoom `5.5` ([BearingLimit.Standard]),
 * turntable globe panning ([GlobePanMode.Turntable]), and elastic rubber-band limits
 * ([CameraElasticity.Standard]). [Fixed] provides fixed-limit hard-wall defaults (`maxPitch =
 * PitchLimit.Fixed(60.0)`, [BearingLimit.Free], [CameraElasticity.None]).
 *
 * @property minZoom Minimum camera zoom. Defaults to `0.0`.
 * @property maxZoom Maximum camera zoom. Defaults to `20.0`.
 * @property minPitch Minimum camera pitch in degrees. Defaults to `0.0`.
 * @property maxPitch Maximum camera pitch ceiling, either fixed or zoom-curved. Defaults to
 *   [PitchLimit.Standard].
 * @property bearingLimit Constraint on camera bearing. Defaults to [BearingLimit.Standard].
 * @property globePanMode How pan, fling, and anchored zoom gestures move the camera on a globe.
 *   Defaults to [GlobePanMode.Turntable].
 * @property elasticity Interactive rubber-band and spring-back parameters when gestures push past
 *   resting limits. Defaults to [CameraElasticity.Standard].
 * @property boundingBox Geographic bounds for the camera, or `null` for no bounds. The map keeps
 *   the whole view inside the bounds: it moves the camera away from their edges, and zooms in when
 *   the bounds are smaller than the view. The view can still show area outside the bounds when
 *   [maxZoom] is below the zoom at which the bounds fill the view, and at its corners with a
 *   bearing or pitch. A box that crosses the antimeridian may use either GeoJSON form: an east
 *   longitude less than the west, or an east longitude past 180°.
 */
@Immutable
public data class CameraConstraints
private constructor(
  public val minZoom: Double,
  public val maxZoom: Double,
  public val minPitch: Double,
  public val maxPitch: PitchLimit,
  public val boundingBox: BoundingBox?,
  public val bearingLimit: BearingLimit,
  public val globePanMode: GlobePanMode,
  public val elasticity: CameraElasticity,
) {
  private constructor(
    builder: Builder,
  ) : this(
    minZoom = builder.minZoom,
    maxZoom = builder.maxZoom,
    minPitch = builder.minPitch,
    maxPitch = builder.maxPitch,
    boundingBox = builder.boundingBox,
    bearingLimit = builder.bearingLimit,
    globePanMode = builder.globePanMode,
    elasticity = builder.elasticity,
  )

  /** Edits [from]; omitted constraints inherit. */
  public constructor(
    from: CameraConstraints = Standard,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  /** Mutable builder for [CameraConstraints]. */
  @MapOptionsDsl
  public class Builder internal constructor(from: CameraConstraints?) {
    /** See [CameraConstraints.minZoom]. */
    public var minZoom: Double = from?.minZoom ?: 0.0

    /** See [CameraConstraints.maxZoom]. */
    public var maxZoom: Double = from?.maxZoom ?: 20.0

    /** See [CameraConstraints.minPitch]. */
    public var minPitch: Double = from?.minPitch ?: 0.0

    /** See [CameraConstraints.maxPitch]. */
    public var maxPitch: PitchLimit = from?.maxPitch ?: PitchLimit.Standard

    /** See [CameraConstraints.boundingBox]. */
    public var boundingBox: BoundingBox? = from?.boundingBox

    /** See [CameraConstraints.bearingLimit]. */
    public var bearingLimit: BearingLimit = from?.bearingLimit ?: BearingLimit.Standard

    /** See [CameraConstraints.globePanMode]. */
    public var globePanMode: GlobePanMode = from?.globePanMode ?: GlobePanMode.Turntable

    /** See [CameraConstraints.elasticity]. */
    public var elasticity: CameraElasticity = from?.elasticity ?: CameraElasticity.Standard

    /** Edits [elasticity] in place. */
    public fun elasticity(block: CameraElasticity.Builder.() -> Unit) {
      elasticity = CameraElasticity(from = elasticity, block = block)
    }
  }

  public companion object {
    /** The engine default camera limits. */
    public val Standard: CameraConstraints = CameraConstraints(Builder(from = null))

    /**
     * Fixed-limit hard-wall defaults: constant `60°` pitch ceiling, unconstrained bearing, and
     * disabled elasticity.
     */
    public val Fixed: CameraConstraints =
      CameraConstraints(Standard) {
        maxPitch = PitchLimit.Fixed(60.0)
        bearingLimit = BearingLimit.Free
        elasticity = CameraElasticity.None
      }
  }
}
