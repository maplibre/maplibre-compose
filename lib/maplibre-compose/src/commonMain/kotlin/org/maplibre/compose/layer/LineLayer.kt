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
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.DpOffsetValue
import org.maplibre.compose.expression.value.DpValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.ImageValue
import org.maplibre.compose.expression.value.LineCap
import org.maplibre.compose.expression.value.LineJoin
import org.maplibre.compose.expression.value.TranslateAnchor
import org.maplibre.compose.expression.value.VectorValue
import org.maplibre.compose.source.VectorSource
import org.maplibre.compose.style.TransitionOptions

/** Builder for styling and visibility properties of [LineLayer]. */
@MapLayerDsl
public class LineLayerBuilder internal constructor() : VectorLayerBuilder() {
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
   * Lines opacity. A value in range `[0..1]`. The expression may use feature properties and feature
   * state.
   */
  public var opacity: Expression<FloatValue> = const(1f)

  /** Timing for changes to [opacity]. Null uses the style's global transition. */
  public var opacityTransition: TransitionOptions? = null

  /**
   * Opacity applied to the layer as a whole. Unlike [opacity] and the alpha of [color], which apply
   * per feature and accumulate where lines overlap, this value is applied once so overlapping lines
   * appear as a single surface. A value in range `[0..1]`.
   */
  public var layerOpacity: Expression<FloatValue>? = null

  /** Timing for changes to [layerOpacity]. Null uses the style's global transition. */
  public var layerOpacityTransition: TransitionOptions? = null

  /**
   * Lines color. The expression may use feature properties and feature state.
   *
   * Ignored if [pattern] is specified.
   */
  public var color: Expression<ColorValue> = const(Color.Black)

  /** Timing for changes to [color]. Null uses the style's global transition. */
  public var colorTransition: TransitionOptions? = null

  /**
   * Specifies the lengths of the alternating dashes and gaps that form the dash pattern. The
   * lengths are later scaled by the line width. To convert a dash length to pixels, multiply the
   * length by the current line width. Note that GeoJSON sources with `lineMetrics = true` specified
   * won't render dashed lines to the expected scale. Also note that zoom-dependent expressions will
   * be evaluated only at integer zoom levels. The expression may use feature properties. Ignored if
   * [pattern] is specified.
   */
  public var dasharray: Expression<VectorValue<Number>>? = null

  /** Timing for changes to [dasharray]. Null uses the style's global transition. */
  public var dasharrayTransition: TransitionOptions? = null

  /**
   * Image to use for drawing image lines. For seamless patterns, image width must be a factor of
   * two (2, 4, 8, ..., 512). Note that zoom-dependent expressions will be evaluated only at integer
   * zoom levels. The expression may use feature properties.
   */
  public var pattern: Expression<ImageValue?>? = null

  /** Timing for changes to [pattern]. Null uses the style's global transition. */
  public var patternTransition: TransitionOptions? = null

  /**
   * Defines a gradient with which to color a line feature. Can only be used with GeoJSON sources
   * that specify `lineMetrics = true`.
   *
   * Ignored if [pattern] or [dasharray] is specified.
   */
  public var gradient: Expression<ColorValue>? = null

  /** Blur applied to the lines. The expression may use feature properties and feature state. */
  public var blur: Expression<DpValue> = const(0.dp)

  /** Timing for changes to [blur]. Null uses the style's global transition. */
  public var blurTransition: TransitionOptions? = null

  /**
   * Thickness of the lines' stroke. The expression may use feature properties and feature state.
   */
  public var width: Expression<DpValue> = const(1.dp)

  /** Timing for changes to [width]. Null uses the style's global transition. */
  public var widthTransition: TransitionOptions? = null

  /**
   * If not `0`, instead of one, two lines, each left and right of each line's actual path are
   * drawn, with the given gap in-between them. The expression may use feature properties and
   * feature state.
   */
  public var gapWidth: Expression<DpValue> = const(0.dp)

  /** Timing for changes to [gapWidth]. Null uses the style's global transition. */
  public var gapWidthTransition: TransitionOptions? = null

  /**
   * The lines' offset. For linear features, a positive value offsets the line to the right,
   * relative to the direction of the line, and a negative value to the left. For polygon features,
   * a positive value results in an inset, and a negative value results in an outset. The expression
   * may use feature properties and feature state.
   */
  public var offset: Expression<DpValue> = const(0.dp)

  /** Timing for changes to [offset]. Null uses the style's global transition. */
  public var offsetTransition: TransitionOptions? = null

  /** Display of line endings. The expression may use feature properties. */
  public var cap: Expression<LineCap> = const(LineCap.Butt)

  /** Display of joined lines. The expression may use feature properties. */
  public var join: Expression<LineJoin> = const(LineJoin.Miter)

  /**
   * Limit at which to automatically convert to bevel join for sharp angles when [join] is
   * [LineJoin.Miter]. The expression may use feature properties.
   */
  public var miterLimit: Expression<FloatValue> = const(2f)

  /**
   * Limit at which to automatically convert to miter join for sharp angles when [join] is
   * [LineJoin.Round]. The expression may use feature properties.
   */
  public var roundLimit: Expression<FloatValue> = const(1.05f)
}

/**
 * A line layer draws polylines and polygons from the [sourceLayer] in the given [source] in the
 * given style as a series of lines and outlines, respectively. If nothing else is specified, these
 * will be black lines of 1 dp width.
 *
 * @param id Unique layer name.
 * @param source Vector data source for this layer.
 * @param sourceLayer Layer to use from the given vector tile [source].
 * @param onClick Function to call when any feature in this layer has been clicked.
 * @param onLongClick Called for a touch long press or secondary mouse click on this layer.
 * @param onDoubleClick Called for a double tap or double click on this layer.
 * @param hitPadding Expands tap queries to a square of this radius in dp; zero uses a point.
 * @param block Configures the layer's properties on [LineLayerBuilder].
 */
@Composable
@MaplibreComposable
public fun LineLayer(
  id: String,
  source: VectorSource,
  sourceLayer: String = "",
  onClick: FeaturesClickHandler? = null,
  onLongClick: FeaturesClickHandler? = null,
  onDoubleClick: FeaturesClickHandler? = null,
  hitPadding: Dp = 0.dp,
  block: LineLayerBuilder.() -> Unit = {},
) {
  val config = LineLayerBuilder().apply(block)
  Layer(
    id = id,
    source = source,
    type = "line",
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
    layout("line-cap", config.cap)
    layout("line-join", config.join)
    layout("line-miter-limit", config.miterLimit)
    layout("line-round-limit", config.roundLimit)
    layout("line-sort-key", config.sortKey)
    paint("line-opacity", config.opacity)
    paintTransition("line-opacity", config.opacityTransition)
    paint("line-layer-opacity", config.layerOpacity)
    paintTransition("line-layer-opacity", config.layerOpacityTransition)
    paint("line-color", config.color)
    paintTransition("line-color", config.colorTransition)
    paint("line-translate", config.translate)
    paintTransition("line-translate", config.translateTransition)
    paint("line-translate-anchor", config.translateAnchor)
    paint("line-width", config.width)
    paintTransition("line-width", config.widthTransition)
    paint("line-gap-width", config.gapWidth)
    paintTransition("line-gap-width", config.gapWidthTransition)
    paint("line-offset", config.offset)
    paintTransition("line-offset", config.offsetTransition)
    paint("line-blur", config.blur)
    paintTransition("line-blur", config.blurTransition)
    paint("line-dasharray", config.dasharray)
    paintTransition("line-dasharray", config.dasharrayTransition)
    paint("line-pattern", config.pattern)
    paintTransition("line-pattern", config.patternTransition)
    paint("line-gradient", config.gradient)
  }
}
