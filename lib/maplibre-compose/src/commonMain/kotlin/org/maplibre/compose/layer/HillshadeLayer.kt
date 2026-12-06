package org.maplibre.compose.layer

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.FloatOrVectorValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.HillshadeMethod
import org.maplibre.compose.expression.value.IlluminationAnchor
import org.maplibre.compose.expression.value.RasterResampling
import org.maplibre.compose.source.RasterDemTileSource
import org.maplibre.compose.style.TransitionOptions

/** Builder for styling and visibility properties of [HillshadeLayer]. */
@MapLayerDsl
public class HillshadeLayerBuilder internal constructor() : LayerBuilder() {
  /** The shading color of areas that face away from the light source. */
  public var shadowColor: Expression<ColorValue> = const(Color.Black)

  /** Timing for changes to [shadowColor]. Null uses the style's global transition. */
  public var shadowColorTransition: TransitionOptions? = null

  /** The shading color of areas that faces towards the light source. */
  public var highlightColor: Expression<ColorValue> = const(Color.White)

  /** Timing for changes to [highlightColor]. Null uses the style's global transition. */
  public var highlightColorTransition: TransitionOptions? = null

  /** The shading color used to accentuate rugged terrain like sharp cliffs and gorges. */
  public var accentColor: Expression<ColorValue> = const(Color.Black)

  /** Timing for changes to [accentColor]. Null uses the style's global transition. */
  public var accentColorTransition: TransitionOptions? = null

  /** The hillshade algorithm to use. */
  public var method: Expression<HillshadeMethod> = const(HillshadeMethod.Standard)

  /**
   * The direction of the light source used to generate the hillshading in degrees. A value in the
   * range of `[0..360)`. `0` means the top of the viewport or north, depending on the value of
   * [illuminationAnchor]. Pass a list of directions, one per light source, when [method] is
   * [HillshadeMethod.Multidirectional].
   */
  public var illuminationDirection: Expression<FloatOrVectorValue<Number>> = const(355f)

  /**
   * The altitude of the light source, in degrees. `0` is sunset and `90` is noon. Pass a list of
   * altitudes, one per light source, when [method] is [HillshadeMethod.Multidirectional].
   */
  public var illuminationAltitude: Expression<FloatOrVectorValue<Number>> = const(45f)

  /** Direction of light source when map is rotated. See [illuminationDirection]. */
  public var illuminationAnchor: Expression<IlluminationAnchor> = const(IlluminationAnchor.Viewport)

  /** Intensity of the hillshade. A value in the range of `[0..1]`. */
  public var exaggeration: Expression<FloatValue> = const(0.5f)

  /** Timing for changes to [exaggeration]. Null uses the style's global transition. */
  public var exaggerationTransition: TransitionOptions? = null

  /**
   * The resampling/interpolation method to use for overscaling, also known as texture magnification
   * filter.
   */
  public var resampling: Expression<RasterResampling>? = null
}

/**
 * Client-side hillshading visualization based on DEM data. The implementation supports Mapbox
 * Terrain RGB, Mapzen Terrarium tiles and custom encodings.
 *
 * @param id Unique layer name.
 * @param source Raster DEM data source for this layer.
 * @param block Configures the layer's properties on [HillshadeLayerBuilder].
 */
@Composable
@MaplibreComposable
public fun HillshadeLayer(
  id: String,
  source: RasterDemTileSource,
  block: HillshadeLayerBuilder.() -> Unit = {},
) {
  val config = HillshadeLayerBuilder().apply(block)
  Layer(
    id = id,
    source = source,
    type = "hillshade",
    onClick = null,
    onLongClick = null,
  ) {
    root("minzoom", JsonPrimitive(config.minZoom))
    root("maxzoom", JsonPrimitive(config.maxZoom))
    layout("visibility", JsonPrimitive(if (config.visible) "visible" else "none"))
    paint("hillshade-method", config.method)
    paint("hillshade-illumination-direction", config.illuminationDirection)
    paint("hillshade-illumination-altitude", config.illuminationAltitude)
    paint("hillshade-illumination-anchor", config.illuminationAnchor)
    paint("hillshade-exaggeration", config.exaggeration)
    paintTransition("hillshade-exaggeration", config.exaggerationTransition)
    paint("resampling", config.resampling)
    paint("hillshade-shadow-color", config.shadowColor)
    paintTransition("hillshade-shadow-color", config.shadowColorTransition)
    paint("hillshade-highlight-color", config.highlightColor)
    paintTransition("hillshade-highlight-color", config.highlightColorTransition)
    paint("hillshade-accent-color", config.accentColor)
    paintTransition("hillshade-accent-color", config.accentColorTransition)
  }
}
