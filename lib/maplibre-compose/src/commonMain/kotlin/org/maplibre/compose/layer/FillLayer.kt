package org.maplibre.compose.layer

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.BooleanValue
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.DpOffsetValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.ImageValue
import org.maplibre.compose.expression.value.TranslateAnchor
import org.maplibre.compose.source.VectorSource
import org.maplibre.compose.style.TransitionOptions

/** Builder for styling and visibility properties of [FillLayer]. */
@MapLayerDsl
public class FillLayerBuilder internal constructor() : VectorLayerBuilder() {
  /**
   * Sorts features within this layer in ascending order based on this value. Features with a higher
   * sort key will appear above features with a lower sort key. The expression may use feature
   * properties.
   */
  public var sortKey: Expression<FloatValue>? = null

  /**
   * The geometry's offset relative to the [translateAnchor]. Negative numbers indicate left and up,
   * respectively.
   */
  public var translate: Expression<DpOffsetValue> = const(DpOffset.Zero)

  /** Timing for changes to [translate]. Null uses the style's global transition. */
  public var translateTransition: TransitionOptions? = null

  /**
   * Frame of reference for offsetting geometry.
   *
   * Ignored if [translate] is not set.
   */
  public var translateAnchor: Expression<TranslateAnchor> = const(TranslateAnchor.Map)

  /**
   * Fill opacity. A value in range `[0..1]`. The expression may use feature properties and feature
   * state.
   */
  public var opacity: Expression<FloatValue> = const(1f)

  /** Timing for changes to [opacity]. Null uses the style's global transition. */
  public var opacityTransition: TransitionOptions? = null

  /**
   * Opacity applied to the layer as a whole. Unlike [opacity] and the alpha of [color], which apply
   * per feature and accumulate where fills overlap, this value is applied once so overlapping fills
   * appear as a single surface. A value in range `[0..1]`.
   */
  public var layerOpacity: Expression<FloatValue>? = null

  /** Timing for changes to [layerOpacity]. Null uses the style's global transition. */
  public var layerOpacityTransition: TransitionOptions? = null

  /**
   * Fill color. The expression may use feature properties and feature state.
   *
   * Ignored if [pattern] is specified.
   */
  public var color: Expression<ColorValue> = const(Color.Black)

  /** Timing for changes to [color]. Null uses the style's global transition. */
  public var colorTransition: TransitionOptions? = null

  /**
   * Image to use for drawing image fills. For seamless patterns, image width and height must be a
   * factor of two (2, 4, 8, ..., 512). Note that zoom-dependent expressions will be evaluated only
   * at integer zoom levels. The expression may use feature properties.
   */
  public var pattern: Expression<ImageValue?>? = null

  /** Timing for changes to [pattern]. Null uses the style's global transition. */
  public var patternTransition: TransitionOptions? = null

  /** Whether or not the fill should be antialiased. */
  public var antialias: Expression<BooleanValue> = const(true)

  private var customOutlineColor: Expression<ColorValue>? = null

  /**
   * The outline color of the fill. The outline is drawn at a hairline width. The expression may use
   * feature properties and feature state.
   *
   * Ignored if [antialias] is `false`.
   */
  public var outlineColor: Expression<ColorValue>
    get() = customOutlineColor ?: color
    set(value) {
      customOutlineColor = value
    }

  private var hasCustomOutlineColorTransition: Boolean = false
  private var customOutlineColorTransition: TransitionOptions? = null

  /**
   * Timing for changes to [outlineColor]. Defaults to [colorTransition], whether or not
   * [outlineColor] is set. Null uses the style's global transition.
   */
  public var outlineColorTransition: TransitionOptions?
    get() = if (hasCustomOutlineColorTransition) customOutlineColorTransition else colorTransition
    set(value) {
      hasCustomOutlineColorTransition = true
      customOutlineColorTransition = value
    }
}

/**
 * A fill layer draws polygons from the [sourceLayer] in the given [source] in the given style as a
 * series of polygon fills. If nothing else is specified, these will be black.
 *
 * @param id Unique layer name.
 * @param source Vector data source for this layer.
 * @param sourceLayer Layer to use from the given vector tile [source].
 * @param onClick Function to call when any feature in this layer has been clicked.
 * @param onLongClick Called for a touch long press or secondary mouse click on this layer.
 * @param onDoubleClick Called for a double tap or double click on this layer.
 * @param hitPadding Expands tap queries to a square of this radius in dp; zero uses a point.
 * @param block Configures the layer's properties on [FillLayerBuilder].
 */
@Composable
@MaplibreComposable
public fun FillLayer(
  id: String,
  source: VectorSource,
  sourceLayer: String = "",
  onClick: FeaturesClickHandler? = null,
  onLongClick: FeaturesClickHandler? = null,
  onDoubleClick: FeaturesClickHandler? = null,
  hitPadding: Dp = 0.dp,
  block: FillLayerBuilder.() -> Unit = {},
) {
  val config = FillLayerBuilder().apply(block)
  Layer(
    id = id,
    source = source,
    type = "fill",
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
    layout("fill-sort-key", config.sortKey)
    paint("fill-antialias", config.antialias)
    paint("fill-opacity", config.opacity)
    paintTransition("fill-opacity", config.opacityTransition)
    paint("fill-layer-opacity", config.layerOpacity)
    paintTransition("fill-layer-opacity", config.layerOpacityTransition)
    paint("fill-color", config.color)
    paintTransition("fill-color", config.colorTransition)
    paint("fill-outline-color", config.outlineColor)
    paintTransition("fill-outline-color", config.outlineColorTransition)
    paint("fill-translate", config.translate)
    paintTransition("fill-translate", config.translateTransition)
    paint("fill-translate-anchor", config.translateAnchor)
    paint("fill-pattern", config.pattern)
    paintTransition("fill-pattern", config.patternTransition)
  }
}
