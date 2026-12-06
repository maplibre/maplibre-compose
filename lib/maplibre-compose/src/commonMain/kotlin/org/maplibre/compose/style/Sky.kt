package org.maplibre.compose.style

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.map.MapOptionsDsl
import org.maplibre.compose.style.internal.putExpression
import org.maplibre.compose.style.internal.putTransition

/**
 * The style's sky: the area above the horizon, and the atmosphere around a globe.
 *
 * The defaults match the style spec's `sky` object. Each expression may use the zoom level. The fog
 * properties apply only with 3D terrain, which this library does not yet expose.
 *
 * @property skyColor The base color for the sky.
 * @property horizonColor The base color at the horizon.
 * @property fogColor The base color for the fog.
 * @property fogGroundBlend How to blend the fog over the 3D terrain. A value in the range of
 *   `[0..1]`, where 0 is the map center and 1 is the horizon.
 * @property horizonFogBlend How to blend the fog color and the horizon color. A value in the range
 *   of `[0..1]`, where 0 uses the horizon color only and 1 uses the fog color only.
 * @property skyHorizonBlend How to blend the sky color and the horizon color. A value in the range
 *   of `[0..1]`, where 1 blends the color at the middle of the sky and 0 uses the sky color only.
 * @property atmosphereBlend How visible the atmosphere around a globe is. A value in the range of
 *   `[0..1]`, where 1 shows the atmosphere and 0 hides it. MapLibre draws the atmosphere only while
 *   the projection shows a globe, and fades it as the camera nears the surface and as the
 *   projection changes to Mercator.
 * @property skyColorTransition Timing for changes to [skyColor]. Null uses the style's global
 *   transition.
 * @property horizonColorTransition Timing for changes to [horizonColor]. Null uses the style's
 *   global transition.
 * @property fogColorTransition Timing for changes to [fogColor]. Null uses the style's global
 *   transition.
 * @property fogGroundBlendTransition Timing for changes to [fogGroundBlend]. Null uses the style's
 *   global transition.
 * @property horizonFogBlendTransition Timing for changes to [horizonFogBlend]. Null uses the
 *   style's global transition.
 * @property skyHorizonBlendTransition Timing for changes to [skyHorizonBlend]. Null uses the
 *   style's global transition.
 * @property atmosphereBlendTransition Timing for changes to [atmosphereBlend]. Null uses the
 *   style's global transition.
 */
@Immutable
public data class Sky
private constructor(
  public val skyColor: Expression<ColorValue>?,
  public val horizonColor: Expression<ColorValue>?,
  public val fogColor: Expression<ColorValue>?,
  public val fogGroundBlend: Expression<FloatValue>?,
  public val horizonFogBlend: Expression<FloatValue>?,
  public val skyHorizonBlend: Expression<FloatValue>?,
  public val atmosphereBlend: Expression<FloatValue>?,
  public val skyColorTransition: TransitionOptions?,
  public val horizonColorTransition: TransitionOptions?,
  public val fogColorTransition: TransitionOptions?,
  public val fogGroundBlendTransition: TransitionOptions?,
  public val horizonFogBlendTransition: TransitionOptions?,
  public val skyHorizonBlendTransition: TransitionOptions?,
  public val atmosphereBlendTransition: TransitionOptions?,
) {
  private constructor(
    builder: Builder,
  ) : this(
    skyColor = builder.skyColor,
    horizonColor = builder.horizonColor,
    fogColor = builder.fogColor,
    fogGroundBlend = builder.fogGroundBlend,
    horizonFogBlend = builder.horizonFogBlend,
    skyHorizonBlend = builder.skyHorizonBlend,
    atmosphereBlend = builder.atmosphereBlend,
    skyColorTransition = builder.skyColorTransition,
    horizonColorTransition = builder.horizonColorTransition,
    fogColorTransition = builder.fogColorTransition,
    fogGroundBlendTransition = builder.fogGroundBlendTransition,
    horizonFogBlendTransition = builder.horizonFogBlendTransition,
    skyHorizonBlendTransition = builder.skyHorizonBlendTransition,
    atmosphereBlendTransition = builder.atmosphereBlendTransition,
  )

  /** Builds a [Sky] starting from [from] and applying [block]. */
  public constructor(
    from: Sky = Standard,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  /** Mutable builder for [Sky]. */
  @MapOptionsDsl
  public class Builder internal constructor(from: Sky?) {
    /** The base color for the sky. */
    public var skyColor: Expression<ColorValue>? =
      if (from != null) from.skyColor else const(Color(0xFF88C6FC))

    /** The base color at the horizon. */
    public var horizonColor: Expression<ColorValue>? =
      if (from != null) from.horizonColor else const(Color.White)

    /** The base color for the fog. */
    public var fogColor: Expression<ColorValue>? =
      if (from != null) from.fogColor else const(Color.White)

    /** How to blend the fog over 3D terrain, in `[0..1]`. */
    public var fogGroundBlend: Expression<FloatValue>? =
      if (from != null) from.fogGroundBlend else const(0.5f)

    /** How to blend the fog color and the horizon color, in `[0..1]`. */
    public var horizonFogBlend: Expression<FloatValue>? =
      if (from != null) from.horizonFogBlend else const(0.8f)

    /** How to blend the sky color and the horizon color, in `[0..1]`. */
    public var skyHorizonBlend: Expression<FloatValue>? =
      if (from != null) from.skyHorizonBlend else const(0.8f)

    /** How visible the atmosphere around a globe is, in `[0..1]`. */
    public var atmosphereBlend: Expression<FloatValue>? =
      if (from != null) from.atmosphereBlend else const(0.8f)

    /** Timing for changes to [skyColor]. Null uses the style's global transition. */
    public var skyColorTransition: TransitionOptions? = from?.skyColorTransition

    /** Timing for changes to [horizonColor]. Null uses the style's global transition. */
    public var horizonColorTransition: TransitionOptions? = from?.horizonColorTransition

    /** Timing for changes to [fogColor]. Null uses the style's global transition. */
    public var fogColorTransition: TransitionOptions? = from?.fogColorTransition

    /** Timing for changes to [fogGroundBlend]. Null uses the style's global transition. */
    public var fogGroundBlendTransition: TransitionOptions? = from?.fogGroundBlendTransition

    /** Timing for changes to [horizonFogBlend]. Null uses the style's global transition. */
    public var horizonFogBlendTransition: TransitionOptions? = from?.horizonFogBlendTransition

    /** Timing for changes to [skyHorizonBlend]. Null uses the style's global transition. */
    public var skyHorizonBlendTransition: TransitionOptions? = from?.skyHorizonBlendTransition

    /** Timing for changes to [atmosphereBlend]. Null uses the style's global transition. */
    public var atmosphereBlendTransition: TransitionOptions? = from?.atmosphereBlendTransition
  }

  public companion object {
    /** The default sky matching the MapLibre style specification. */
    public val Standard: Sky = Sky(Builder(from = null))
  }

  internal fun toJson(): JsonObject = buildJsonObject {
    putExpression("sky-color", skyColor)
    putExpression("horizon-color", horizonColor)
    putExpression("fog-color", fogColor)
    putExpression("fog-ground-blend", fogGroundBlend)
    putExpression("horizon-fog-blend", horizonFogBlend)
    putExpression("sky-horizon-blend", skyHorizonBlend)
    putExpression("atmosphere-blend", atmosphereBlend)
    putTransition("sky-color", skyColorTransition)
    putTransition("horizon-color", horizonColorTransition)
    putTransition("fog-color", fogColorTransition)
    putTransition("fog-ground-blend", fogGroundBlendTransition)
    putTransition("horizon-fog-blend", horizonFogBlendTransition)
    putTransition("sky-horizon-blend", skyHorizonBlendTransition)
    putTransition("atmosphere-blend", atmosphereBlendTransition)
  }
}
