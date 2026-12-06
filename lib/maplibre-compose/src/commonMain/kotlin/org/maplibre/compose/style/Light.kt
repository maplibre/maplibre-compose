package org.maplibre.compose.style

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.IlluminationAnchor
import org.maplibre.compose.expression.value.VectorValue
import org.maplibre.compose.map.MapOptionsDsl
import org.maplibre.compose.style.internal.putExpression
import org.maplibre.compose.style.internal.putTransition

/**
 * The style's global light source, which shades extruded geometry such as a
 * [FillExtrusionLayer][org.maplibre.compose.layer.FillExtrusionLayer].
 *
 * The defaults match the style spec's `light` object. Each expression may use the zoom level.
 *
 * @property anchor Whether extruded geometries are lit relative to the map or viewport.
 * @property position Position of the light source relative to lit geometries, as `[r, a, p]`: `r`
 *   is the distance from the center of the base of an object to its light, `a` is the azimuthal
 *   angle of the light in degrees clockwise from 0° (the top of the viewport when [anchor] is
 *   [IlluminationAnchor.Viewport], or due north when it is [IlluminationAnchor.Map]), and `p` is
 *   the polar angle of the light from 0° (directly above) to 180° (directly below).
 * @property color Color tint for lighting extruded geometries.
 * @property intensity Intensity of lighting. A value in the range of `[0..1]`; higher numbers
 *   present as more extreme contrast.
 * @property positionTransition Timing for changes to [position]. Null uses the style's global
 *   transition.
 * @property colorTransition Timing for changes to [color]. Null uses the style's global transition.
 * @property intensityTransition Timing for changes to [intensity]. Null uses the style's global
 *   transition.
 */
@Immutable
public data class Light
private constructor(
  public val anchor: Expression<IlluminationAnchor>?,
  public val position: Expression<VectorValue<Number>>?,
  public val color: Expression<ColorValue>?,
  public val intensity: Expression<FloatValue>?,
  public val positionTransition: TransitionOptions?,
  public val colorTransition: TransitionOptions?,
  public val intensityTransition: TransitionOptions?,
) {
  private constructor(
    builder: Builder,
  ) : this(
    anchor = builder.anchor,
    position = builder.position,
    color = builder.color,
    intensity = builder.intensity,
    positionTransition = builder.positionTransition,
    colorTransition = builder.colorTransition,
    intensityTransition = builder.intensityTransition,
  )

  /** Builds a [Light] starting from [from] and applying [block]. */
  public constructor(
    from: Light = Standard,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  /** Mutable builder for [Light]. */
  @MapOptionsDsl
  public class Builder internal constructor(from: Light?) {
    /** Whether extruded geometries are lit relative to the map or viewport. */
    public var anchor: Expression<IlluminationAnchor>? =
      if (from != null) from.anchor else const(IlluminationAnchor.Viewport)

    /** Position of the light source relative to lit geometries, as `[r, a, p]`. */
    public var position: Expression<VectorValue<Number>>? =
      if (from != null) from.position else const(listOf(1.15f, 210f, 30f))

    /** Color tint for lighting extruded geometries. */
    public var color: Expression<ColorValue>? = if (from != null) from.color else const(Color.White)

    /** Intensity of lighting in `[0..1]`. */
    public var intensity: Expression<FloatValue>? =
      if (from != null) from.intensity else const(0.5f)

    /** Timing for changes to [position]. Null uses the style's global transition. */
    public var positionTransition: TransitionOptions? = from?.positionTransition

    /** Timing for changes to [color]. Null uses the style's global transition. */
    public var colorTransition: TransitionOptions? = from?.colorTransition

    /** Timing for changes to [intensity]. Null uses the style's global transition. */
    public var intensityTransition: TransitionOptions? = from?.intensityTransition
  }

  public companion object {
    /** The default light matching the MapLibre style specification. */
    public val Standard: Light = Light(Builder(from = null))
  }

  internal fun toJson(): JsonObject = buildJsonObject {
    putExpression("anchor", anchor)
    putExpression("position", position)
    putExpression("color", color)
    putExpression("intensity", intensity)
    putTransition("position", positionTransition)
    putTransition("color", colorTransition)
    putTransition("intensity", intensityTransition)
  }
}
