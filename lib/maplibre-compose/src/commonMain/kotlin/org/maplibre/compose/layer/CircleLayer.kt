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
import org.maplibre.compose.expression.value.CirclePitchAlignment
import org.maplibre.compose.expression.value.CirclePitchScale
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.DpOffsetValue
import org.maplibre.compose.expression.value.DpValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.TranslateAnchor
import org.maplibre.compose.source.VectorSource
import org.maplibre.compose.style.TransitionOptions

/** Builder for styling and visibility properties of [CircleLayer]. */
@MapLayerDsl
public class CircleLayerBuilder internal constructor() : VectorLayerBuilder() {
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
   * Circles opacity. A value in range `[0..1]`. The expression may use feature properties and
   * feature state.
   */
  public var opacity: Expression<FloatValue> = const(1f)

  /** Timing for changes to [opacity]. Null uses the style's global transition. */
  public var opacityTransition: TransitionOptions? = null

  /** Circles fill color. The expression may use feature properties and feature state. */
  public var color: Expression<ColorValue> = const(Color.Black)

  /** Timing for changes to [color]. Null uses the style's global transition. */
  public var colorTransition: TransitionOptions? = null

  /**
   * Amount to blur the circle. A value of `1` blurs the circle such that only the centerpoint has
   * full opacity. The expression may use feature properties and feature state.
   */
  public var blur: Expression<FloatValue> = const(0f)

  /** Timing for changes to [blur]. Null uses the style's global transition. */
  public var blurTransition: TransitionOptions? = null

  /** Circles radius. The expression may use feature properties and feature state. */
  public var radius: Expression<DpValue> = const(5.dp)

  /** Timing for changes to [radius]. Null uses the style's global transition. */
  public var radiusTransition: TransitionOptions? = null

  /**
   * Opacity of the circles' stroke. The expression may use feature properties and feature state.
   */
  public var strokeOpacity: Expression<FloatValue> = const(1f)

  /** Timing for changes to [strokeOpacity]. Null uses the style's global transition. */
  public var strokeOpacityTransition: TransitionOptions? = null

  /** Circles' stroke color. The expression may use feature properties and feature state. */
  public var strokeColor: Expression<ColorValue> = const(Color.Black)

  /** Timing for changes to [strokeColor]. Null uses the style's global transition. */
  public var strokeColorTransition: TransitionOptions? = null

  /**
   * Thickness of the circles' stroke. Strokes are placed outside of the [radius]. The expression
   * may use feature properties and feature state.
   */
  public var strokeWidth: Expression<DpValue> = const(0.dp)

  /** Timing for changes to [strokeWidth]. Null uses the style's global transition. */
  public var strokeWidthTransition: TransitionOptions? = null

  /** Scaling behavior of circles when the map is pitched. */
  public var pitchScale: Expression<CirclePitchScale> = const(CirclePitchScale.Map)

  /** Orientation of circles when the map is pitched. */
  public var pitchAlignment: Expression<CirclePitchAlignment> = const(CirclePitchAlignment.Viewport)
}

/**
 * A circle layer draws points from the [sourceLayer] in the given [source] in the given style as a
 * circles. If nothing else is specified, these will be black dots of 5 dp radius.
 *
 * @param id Unique layer name.
 * @param source Vector data source for this layer.
 * @param sourceLayer Layer to use from the given vector tile [source].
 * @param onClick Function to call when any feature in this layer has been clicked.
 * @param onLongClick Called for a touch long press or secondary mouse click on this layer.
 * @param onDoubleClick Called for a double tap or double click on this layer.
 * @param hitPadding Expands tap queries to a square of this radius in dp; zero uses a point.
 * @param block Configures the layer's properties on [CircleLayerBuilder].
 */
@Composable
@MaplibreComposable
public fun CircleLayer(
  id: String,
  source: VectorSource,
  sourceLayer: String = "",
  onClick: FeaturesClickHandler? = null,
  onLongClick: FeaturesClickHandler? = null,
  onDoubleClick: FeaturesClickHandler? = null,
  hitPadding: Dp = 0.dp,
  block: CircleLayerBuilder.() -> Unit = {},
) {
  val config = CircleLayerBuilder().apply(block)
  Layer(
    id = id,
    source = source,
    type = "circle",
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
    layout("circle-sort-key", config.sortKey)
    paint("circle-radius", config.radius)
    paintTransition("circle-radius", config.radiusTransition)
    paint("circle-color", config.color)
    paintTransition("circle-color", config.colorTransition)
    paint("circle-blur", config.blur)
    paintTransition("circle-blur", config.blurTransition)
    paint("circle-opacity", config.opacity)
    paintTransition("circle-opacity", config.opacityTransition)
    paint("circle-translate", config.translate)
    paintTransition("circle-translate", config.translateTransition)
    paint("circle-translate-anchor", config.translateAnchor)
    paint("circle-pitch-scale", config.pitchScale)
    paint("circle-pitch-alignment", config.pitchAlignment)
    paint("circle-stroke-width", config.strokeWidth)
    paintTransition("circle-stroke-width", config.strokeWidthTransition)
    paint("circle-stroke-color", config.strokeColor)
    paintTransition("circle-stroke-color", config.strokeColorTransition)
    paint("circle-stroke-opacity", config.strokeOpacity)
    paintTransition("circle-stroke-opacity", config.strokeOpacityTransition)
  }
}
