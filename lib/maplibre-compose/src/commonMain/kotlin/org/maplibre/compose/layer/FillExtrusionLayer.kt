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

/** Builder for styling and visibility properties of [FillExtrusionLayer]. */
@MapLayerDsl
public class FillExtrusionLayerBuilder internal constructor() : VectorLayerBuilder() {
  /**
   * The distance in meters from each fill extrusion corner, measured along the adjacent edges, that
   * is replaced by a rounded corner. A value in the range of `[0..infinity)`. A value of `0` leaves
   * corners sharp.
   */
  public var roundedCornerDistance: Expression<FloatValue>? = null

  /**
   * The geometry's offset relative to the [translateAnchor]. Negative numbers indicate left and up
   * (on the flat plane), respectively.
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
   * The opacity of the entire fill extrusion layer. This is rendered on a per-layer, not
   * per-feature, basis, and data-driven styling is not available. A value in range `[0..1]`.
   */
  public var opacity: Expression<FloatValue> = const(1f)

  /** Timing for changes to [opacity]. Null uses the style's global transition. */
  public var opacityTransition: TransitionOptions? = null

  /**
   * The base color of the extruded fill. The extrusion's surfaces will be shaded differently based
   * on this color in combination with the style light, which
   * [org.maplibre.compose.style.MapStyleState.light] reads and writes. The alpha component of the
   * specified color is ignored. The expression may use feature properties and feature state.
   * Ignored if [pattern] is specified.
   */
  public var color: Expression<ColorValue> = const(Color.Black)

  /** Timing for changes to [color]. Null uses the style's global transition. */
  public var colorTransition: TransitionOptions? = null

  /**
   * Name of image in sprite to use for drawing images on extruded fills. For seamless patterns,
   * image width and height must be a factor of two (2, 4, 8, ..., 512). Note that zoom-dependent
   * expressions will be evaluated only at integer zoom levels. The expression may use feature
   * properties.
   */
  public var pattern: Expression<ImageValue?>? = null

  /** Timing for changes to [pattern]. Null uses the style's global transition. */
  public var patternTransition: TransitionOptions? = null

  /**
   * The height in meters with which to extrude the geometries, i.e. the upper end of the 3D
   * polygon. A value in the range of `[0..infinity)`. The expression may use feature properties and
   * feature state.
   */
  public var height: Expression<FloatValue> = const(0f)

  /** Timing for changes to [height]. Null uses the style's global transition. */
  public var heightTransition: TransitionOptions? = null

  /**
   * The height in meters with which to extrude the base of the geometries, i.e. the lower end of
   * the 3D polygon. A value in the range of `[0..infinity)`. Must be less than or equal to
   * [height]. The expression may use feature properties and feature state.
   */
  public var base: Expression<FloatValue> = const(0f)

  /** Timing for changes to [base]. Null uses the style's global transition. */
  public var baseTransition: TransitionOptions? = null

  /**
   * Whether to apply a vertical gradient to the sides of this layer. If `true`, sides will be
   * shaded slightly darker farther down.
   */
  public var verticalGradient: Expression<BooleanValue> = const(true)
}

/**
 * A fill extrusion layer draws polygons from the [sourceLayer] in the given [source] in the given
 * style as a series of extruded polygon fills, i.e. a polygon with a certain extent on the z-axis.
 * If nothing else is specified, these 3D polygons will be black and flat.
 *
 * @param id Unique layer name.
 * @param source Vector data source for this layer.
 * @param sourceLayer Layer to use from the given vector tile [source].
 * @param onClick Function to call when any feature in this layer has been clicked.
 * @param onLongClick Called for a touch long press or secondary mouse click on this layer.
 * @param onDoubleClick Called for a double tap or double click on this layer.
 * @param hitPadding Expands tap queries to a square of this radius in dp; zero uses a point.
 * @param block Configures the layer's properties on [FillExtrusionLayerBuilder].
 */
@Composable
@MaplibreComposable
public fun FillExtrusionLayer(
  id: String,
  source: VectorSource,
  sourceLayer: String = "",
  onClick: FeaturesClickHandler? = null,
  onLongClick: FeaturesClickHandler? = null,
  onDoubleClick: FeaturesClickHandler? = null,
  hitPadding: Dp = 0.dp,
  block: FillExtrusionLayerBuilder.() -> Unit = {},
) {
  val config = FillExtrusionLayerBuilder().apply(block)
  Layer(
    id = id,
    source = source,
    type = "fill-extrusion",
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
    layout("fill-extrusion-rounded-corner-distance", config.roundedCornerDistance)
    paint("fill-extrusion-translate", config.translate)
    paintTransition("fill-extrusion-translate", config.translateTransition)
    paint("fill-extrusion-translate-anchor", config.translateAnchor)
    paint("fill-extrusion-opacity", config.opacity)
    paintTransition("fill-extrusion-opacity", config.opacityTransition)
    paint("fill-extrusion-color", config.color)
    paintTransition("fill-extrusion-color", config.colorTransition)
    paint("fill-extrusion-pattern", config.pattern)
    paintTransition("fill-extrusion-pattern", config.patternTransition)
    paint("fill-extrusion-height", config.height)
    paintTransition("fill-extrusion-height", config.heightTransition)
    paint("fill-extrusion-base", config.base)
    paintTransition("fill-extrusion-base", config.baseTransition)
    paint("fill-extrusion-vertical-gradient", config.verticalGradient)
  }
}
