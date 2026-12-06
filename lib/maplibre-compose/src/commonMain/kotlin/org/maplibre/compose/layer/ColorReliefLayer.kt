package org.maplibre.compose.layer

import androidx.compose.runtime.Composable
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.RasterResampling
import org.maplibre.compose.source.RasterDemTileSource
import org.maplibre.compose.style.TransitionOptions

/** Builder for styling and visibility properties of [ColorReliefLayer]. */
@MapLayerDsl
public class ColorReliefLayerBuilder internal constructor() : LayerBuilder() {
  /**
   * Defines the color of each pixel based on its elevation. Should be an expression that uses
   * [elevation][org.maplibre.compose.expression.dsl.elevation] as input.
   */
  public var color: Expression<ColorValue> = LayerDefaults.ColorReliefColors

  /** The global opacity at which the color relief layer will be drawn. */
  public var opacity: Expression<FloatValue> = const(1f)

  /** Timing for changes to [opacity]. Null uses the style's global transition. */
  public var opacityTransition: TransitionOptions? = null

  /**
   * The resampling/interpolation method to use for overscaling, also known as texture magnification
   * filter.
   */
  public var resampling: Expression<RasterResampling>? = null
}

/**
 * Client-side elevation coloring ([hypsometric
 * tinting](https://en.wikipedia.org/wiki/Hypsometric_tints)) based on DEM data. The implementation
 * supports Mapbox Terrain RGB, Mapzen Terrarium tiles and custom encodings.
 *
 * @param id Unique layer name.
 * @param source Raster DEM data source for this layer.
 * @param block Configures the layer's properties on [ColorReliefLayerBuilder].
 */
@Composable
@MaplibreComposable
public fun ColorReliefLayer(
  id: String,
  source: RasterDemTileSource,
  block: ColorReliefLayerBuilder.() -> Unit = {},
) {
  val config = ColorReliefLayerBuilder().apply(block)
  Layer(
    id = id,
    source = source,
    type = "color-relief",
    onClick = null,
    onLongClick = null,
  ) {
    root("minzoom", JsonPrimitive(config.minZoom))
    root("maxzoom", JsonPrimitive(config.maxZoom))
    layout("visibility", JsonPrimitive(if (config.visible) "visible" else "none"))
    paint("color-relief-color", config.color)
    paint("color-relief-opacity", config.opacity)
    paintTransition("color-relief-opacity", config.opacityTransition)
    paint("resampling", config.resampling)
  }
}
