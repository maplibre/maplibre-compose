package org.maplibre.compose.layer

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.ImageValue
import org.maplibre.compose.style.TransitionOptions

/** Builder for styling and visibility properties of [BackgroundLayer]. */
@MapLayerDsl
public class BackgroundLayerBuilder internal constructor() : LayerBuilder() {
  /** Background opacity. A value in range `[0..1]`. */
  public var opacity: Expression<FloatValue> = const(1f)

  /** Timing for changes to [opacity]. Null uses the style's global transition. */
  public var opacityTransition: TransitionOptions? = null

  /**
   * Background color.
   *
   * Ignored if [pattern] is specified.
   */
  public var color: Expression<ColorValue> = const(Color.Black)

  /** Timing for changes to [color]. Null uses the style's global transition. */
  public var colorTransition: TransitionOptions? = null

  /**
   * Image to use for drawing image fills. For seamless patterns, image width and height must be a
   * factor of two (2, 4, 8, ..., 512). Note that zoom-dependent expressions will be evaluated only
   * at integer zoom levels.
   */
  public var pattern: Expression<ImageValue?>? = null

  /** Timing for changes to [pattern]. Null uses the style's global transition. */
  public var patternTransition: TransitionOptions? = null
}

/**
 * The background layer just draws the map background, by default, plain black.
 *
 * @param id Unique layer name.
 * @param block Configures the layer's properties on [BackgroundLayerBuilder].
 */
@Composable
@MaplibreComposable
public fun BackgroundLayer(
  id: String,
  block: BackgroundLayerBuilder.() -> Unit = {},
) {
  val config = BackgroundLayerBuilder().apply(block)
  Layer(
    id = id,
    type = "background",
    onClick = null,
    onLongClick = null,
  ) {
    root("minzoom", JsonPrimitive(config.minZoom))
    root("maxzoom", JsonPrimitive(config.maxZoom))
    layout("visibility", JsonPrimitive(if (config.visible) "visible" else "none"))
    paint("background-color", config.color)
    paintTransition("background-color", config.colorTransition)
    paint("background-pattern", config.pattern)
    paintTransition("background-pattern", config.patternTransition)
    paint("background-opacity", config.opacity)
    paintTransition("background-opacity", config.opacityTransition)
  }
}
