package org.maplibre.compose.demoapp.demos.ngon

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
import org.maplibre.compose.expression.value.CirclePitchAlignment
import org.maplibre.compose.expression.value.CirclePitchScale
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.DpOffsetValue
import org.maplibre.compose.expression.value.DpValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.TranslateAnchor
import org.maplibre.compose.layer.FeaturesClickHandler
import org.maplibre.compose.layer.Layer
import org.maplibre.compose.layer.MapLayerDsl
import org.maplibre.compose.source.Source
import org.maplibre.compose.style.TransitionOptions

/** Builder for styling and visibility properties of [NgonLayer]. */
@MapLayerDsl
class NgonLayerBuilder {
  /** The minimum zoom level for the layer, in `[0..24]`. */
  var minZoom: Float = 0.0f

  /** The maximum zoom level for the layer, in `[0..24]`. */
  var maxZoom: Float = 24.0f

  /** Only features matching this expression are drawn. */
  var filter: Expression<BooleanValue>? = null

  /** Whether the layer is displayed. */
  var visible: Boolean = true

  /** Circumradius of the polygon. */
  var radius: Expression<DpValue> = const(5.dp)
  var radiusTransition: TransitionOptions? = null

  /** Number of sides, in `[3..360]`; the plugin rounds to a whole number. */
  var corners: Expression<FloatValue> = const(5f)
  var cornersTransition: TransitionOptions? = null

  /** Clockwise rotation in degrees. At zero, one corner points up. */
  var rotate: Expression<FloatValue> = const(0f)
  var rotateTransition: TransitionOptions? = null

  /** Fill color. */
  var color: Expression<ColorValue> = const(Color.Black)
  var colorTransition: TransitionOptions? = null

  /** Softens the edge; `1` fades from the center to the edge. */
  var blur: Expression<FloatValue> = const(0f)
  var blurTransition: TransitionOptions? = null

  /** Fill opacity in `[0..1]`. */
  var opacity: Expression<FloatValue> = const(1f)
  var opacityTransition: TransitionOptions? = null

  /** Outline thickness, drawn outside the [radius]. */
  var strokeWidth: Expression<DpValue> = const(0.dp)
  var strokeWidthTransition: TransitionOptions? = null

  /** Outline color. */
  var strokeColor: Expression<ColorValue> = const(Color.Black)
  var strokeColorTransition: TransitionOptions? = null

  /** Outline opacity in `[0..1]`. */
  var strokeOpacity: Expression<FloatValue> = const(1f)
  var strokeOpacityTransition: TransitionOptions? = null

  /** Offset relative to [translateAnchor]; negative values move left and up. */
  var translate: Expression<DpOffsetValue> = const(DpOffset.Zero)
  var translateTransition: TransitionOptions? = null

  /** Frame of reference for [translate]. */
  var translateAnchor: Expression<TranslateAnchor> = const(TranslateAnchor.Map)

  /** Whether polygons lie on the map or face the viewport when the map is pitched. */
  var pitchAlignment: Expression<CirclePitchAlignment> = const(CirclePitchAlignment.Viewport)

  /** Whether polygons shrink with distance when the map is pitched. */
  var pitchScale: Expression<CirclePitchScale> = const(CirclePitchScale.Map)
}

/**
 * Draws each point in [source] as a regular polygon with `corners` sides, rendered by MapLibre
 * Native's sample n-gon layer plugin. A typed wrapper over the generic [Layer]: each paint property
 * the plugin declares is a property on [NgonLayerBuilder] with the expression types the built-in
 * layers use. The plugin must be registered first; see [NgonPlugin].
 */
@Composable
@MaplibreComposable
fun NgonLayer(
  id: String,
  source: Source,
  sourceLayer: String = "",
  onClick: FeaturesClickHandler? = null,
  onLongClick: FeaturesClickHandler? = null,
  onDoubleClick: FeaturesClickHandler? = null,
  hitPadding: Dp = 0.dp,
  block: NgonLayerBuilder.() -> Unit = {},
) {
  val config = NgonLayerBuilder().apply(block)
  Layer(
    id = id,
    type = "ngon",
    source = source,
    onClick = onClick,
    onLongClick = onLongClick,
    onDoubleClick = onDoubleClick,
    hitPadding = hitPadding,
  ) {
    if (sourceLayer.isNotEmpty()) root("source-layer", JsonPrimitive(sourceLayer))
    root("minzoom", JsonPrimitive(config.minZoom))
    root("maxzoom", JsonPrimitive(config.maxZoom))
    root("filter", config.filter)
    layout("visibility", JsonPrimitive(if (config.visible) "visible" else "none"))
    paint("ngon-radius", config.radius)
    paintTransition("ngon-radius", config.radiusTransition)
    paint("ngon-corners", config.corners)
    paintTransition("ngon-corners", config.cornersTransition)
    paint("ngon-rotate", config.rotate)
    paintTransition("ngon-rotate", config.rotateTransition)
    paint("ngon-color", config.color)
    paintTransition("ngon-color", config.colorTransition)
    paint("ngon-blur", config.blur)
    paintTransition("ngon-blur", config.blurTransition)
    paint("ngon-opacity", config.opacity)
    paintTransition("ngon-opacity", config.opacityTransition)
    paint("ngon-stroke-width", config.strokeWidth)
    paintTransition("ngon-stroke-width", config.strokeWidthTransition)
    paint("ngon-stroke-color", config.strokeColor)
    paintTransition("ngon-stroke-color", config.strokeColorTransition)
    paint("ngon-stroke-opacity", config.strokeOpacity)
    paintTransition("ngon-stroke-opacity", config.strokeOpacityTransition)
    paint("ngon-translate", config.translate)
    paintTransition("ngon-translate", config.translateTransition)
    paint("ngon-translate-anchor", config.translateAnchor)
    paint("ngon-pitch-alignment", config.pitchAlignment)
    paint("ngon-pitch-scale", config.pitchScale)
  }
}
