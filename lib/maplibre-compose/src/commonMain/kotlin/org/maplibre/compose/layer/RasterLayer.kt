package org.maplibre.compose.layer

import androidx.compose.runtime.Composable
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.MillisecondsValue
import org.maplibre.compose.expression.value.RasterResampling
import org.maplibre.compose.source.RasterSource
import org.maplibre.compose.style.TransitionOptions

/** Builder for styling and visibility properties of [RasterLayer]. */
@MapLayerDsl
public class RasterLayerBuilder internal constructor() : LayerBuilder() {
  /** The opacity at which the texture will be drawn. A value in range `[0..1]`. */
  public var opacity: Expression<FloatValue> = const(1f)

  /** Timing for changes to [opacity]. Null uses the style's global transition. */
  public var opacityTransition: TransitionOptions? = null

  /** Rotates hues around the color wheel. Unit in degrees, i.e. a value in range `[0..360)`. */
  public var hueRotate: Expression<FloatValue> = const(0f)

  /** Timing for changes to [hueRotate]. Null uses the style's global transition. */
  public var hueRotateTransition: TransitionOptions? = null

  /**
   * Increase or reduce the brightness of the image. The value is the minimum brightness. A value in
   * range `[0..1]`.
   */
  public var brightnessMin: Expression<FloatValue> = const(0f)

  /** Timing for changes to [brightnessMin]. Null uses the style's global transition. */
  public var brightnessMinTransition: TransitionOptions? = null

  /**
   * Increase or reduce the brightness of the image. The value is the maximum brightness. A value in
   * range `[0..1]`.
   */
  public var brightnessMax: Expression<FloatValue> = const(1f)

  /** Timing for changes to [brightnessMax]. Null uses the style's global transition. */
  public var brightnessMaxTransition: TransitionOptions? = null

  /** Increase or reduce the saturation of the image. A value in range `[-1..1]`. */
  public var saturation: Expression<FloatValue> = const(0f)

  /** Timing for changes to [saturation]. Null uses the style's global transition. */
  public var saturationTransition: TransitionOptions? = null

  /** Increase or reduce the contrast of the image. A value in range `[-1..1]`. */
  public var contrast: Expression<FloatValue> = const(0f)

  /** Timing for changes to [contrast]. Null uses the style's global transition. */
  public var contrastTransition: TransitionOptions? = null

  /**
   * The resampling/interpolation method to use for overscaling, also known as texture magnification
   * filter.
   */
  public var resampling: Expression<RasterResampling> = const(RasterResampling.Linear)

  /**
   * Fade duration in milliseconds when a new tile is added, or when a video is started or its
   * coordinates are updated. A value in range `[0..infinity)`. This times the cross-fade between
   * tiles; the `*Transition` parameters time changes to the paint values themselves.
   */
  public var fadeDuration: Expression<MillisecondsValue> = const(300.milliseconds)
}

/**
 * Raster map textures such as satellite imagery.
 *
 * @param id Unique layer name.
 * @param source Raster tile or image source for this layer.
 * @param block Configures the layer's properties on [RasterLayerBuilder].
 */
@Composable
@MaplibreComposable
public fun RasterLayer(
  id: String,
  source: RasterSource,
  block: RasterLayerBuilder.() -> Unit = {},
) {
  val config = RasterLayerBuilder().apply(block)
  Layer(
    id = id,
    source = source,
    type = "raster",
    onClick = null,
    onLongClick = null,
  ) {
    root("minzoom", JsonPrimitive(config.minZoom))
    root("maxzoom", JsonPrimitive(config.maxZoom))
    layout("visibility", JsonPrimitive(if (config.visible) "visible" else "none"))
    paint("raster-opacity", config.opacity)
    paintTransition("raster-opacity", config.opacityTransition)
    paint("raster-hue-rotate", config.hueRotate)
    paintTransition("raster-hue-rotate", config.hueRotateTransition)
    paint("raster-brightness-min", config.brightnessMin)
    paintTransition("raster-brightness-min", config.brightnessMinTransition)
    paint("raster-brightness-max", config.brightnessMax)
    paintTransition("raster-brightness-max", config.brightnessMaxTransition)
    paint("raster-saturation", config.saturation)
    paintTransition("raster-saturation", config.saturationTransition)
    paint("raster-contrast", config.contrast)
    paintTransition("raster-contrast", config.contrastTransition)
    paint("raster-resampling", config.resampling)
    paint("raster-fade-duration", config.fadeDuration)
  }
}
