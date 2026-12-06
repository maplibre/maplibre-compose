package org.maplibre.compose.layer

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.DpValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.source.VectorSource
import org.maplibre.compose.style.TransitionOptions

/** Builder for styling and visibility properties of [HeatmapLayer]. */
@MapLayerDsl
public class HeatmapLayerBuilder internal constructor() : VectorLayerBuilder() {
  /**
   * Defines the color of each pixel based on its density value in a heatmap. Should be an
   * expression that uses [heatmapDensity][org.maplibre.compose.expression.dsl.heatmapDensity] as
   * input.
   */
  public var color: Expression<ColorValue> = LayerDefaults.HeatmapColors

  /** The global opacity at which the heatmap layer will be drawn. */
  public var opacity: Expression<FloatValue> = const(1f)

  /** Timing for changes to [opacity]. Null uses the style's global transition. */
  public var opacityTransition: TransitionOptions? = null

  /**
   * Radius of influence of one heatmap point. Increasing the value makes the heatmap smoother, but
   * less detailed. The expression may use feature properties and feature state.
   */
  public var radius: Expression<DpValue> = const(30.dp)

  /** Timing for changes to [radius]. Null uses the style's global transition. */
  public var radiusTransition: TransitionOptions? = null

  /**
   * A measure of how much an individual point contributes to the heatmap. A value of 10 would be
   * equivalent to having 10 points of weight 1 in the same spot. Especially useful when combined
   * with clustering. A value in the range of `[0..infinity)`. The expression may use feature
   * properties and feature state.
   */
  public var weight: Expression<FloatValue> = const(1f)

  /**
   * Similar to [weight] but controls the intensity of the heatmap globally. Primarily used for
   * adjusting the heatmap based on zoom level.
   */
  public var intensity: Expression<FloatValue> = const(1f)

  /** Timing for changes to [intensity]. Null uses the style's global transition. */
  public var intensityTransition: TransitionOptions? = null
}

/**
 * A heatmap layer draws points from the [sourceLayer] in the given [source] as a heatmap.
 *
 * @param id Unique layer name.
 * @param source Vector data source for this layer.
 * @param sourceLayer Layer to use from the given vector tile [source].
 * @param onClick Function to call when any feature in this layer has been clicked.
 * @param onLongClick Called for a touch long press or secondary mouse click on this layer.
 * @param onDoubleClick Called for a double tap or double click on this layer.
 * @param hitPadding Expands tap queries to a square of this radius in dp; zero uses a point.
 * @param block Configures the layer's properties on [HeatmapLayerBuilder].
 */
@Composable
@MaplibreComposable
public fun HeatmapLayer(
  id: String,
  source: VectorSource,
  sourceLayer: String = "",
  onClick: FeaturesClickHandler? = null,
  onLongClick: FeaturesClickHandler? = null,
  onDoubleClick: FeaturesClickHandler? = null,
  hitPadding: Dp = 0.dp,
  block: HeatmapLayerBuilder.() -> Unit = {},
) {
  val config = HeatmapLayerBuilder().apply(block)
  Layer(
    id = id,
    source = source,
    type = "heatmap",
    onClick = onClick,
    onLongClick = onLongClick,
    onDoubleClick = onDoubleClick,
    hitPadding = hitPadding,
  ) {
    root("source-layer", JsonPrimitive(sourceLayer))
    root("minzoom", JsonPrimitive(config.minZoom))
    root("maxzoom", JsonPrimitive(config.maxZoom))
    root("filter", config.filter)
    layout("visibility", JsonPrimitive(if (config.visible) "visible" else "none"))
    paint("heatmap-radius", config.radius)
    paintTransition("heatmap-radius", config.radiusTransition)
    paint("heatmap-weight", config.weight)
    paint("heatmap-intensity", config.intensity)
    paintTransition("heatmap-intensity", config.intensityTransition)
    paint("heatmap-color", config.color)
    paint("heatmap-opacity", config.opacity)
    paintTransition("heatmap-opacity", config.opacityTransition)
  }
}
