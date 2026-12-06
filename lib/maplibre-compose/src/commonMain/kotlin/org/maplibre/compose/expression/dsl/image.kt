package org.maplibre.compose.expression.dsl

import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.internal.BitmapLiteral
import org.maplibre.compose.expression.internal.PainterLiteral
import org.maplibre.compose.expression.value.ImageValue
import org.maplibre.compose.expression.value.StringValue
import org.maplibre.compose.style.ImageStretch

/**
 * Returns an image type for use in `iconImage` (see
 * [SymbolLayer][org.maplibre.compose.layer.SymbolLayer]), `pattern` entries (see
 * [BackgroundLayer][org.maplibre.compose.layer.BackgroundLayer],
 * [FillLayer][org.maplibre.compose.layer.FillLayer],
 * [FillExtrusionLayer][org.maplibre.compose.layer.FillExtrusionLayer],
 * [LineLayer][org.maplibre.compose.layer.LineLayer]) and as a section in the [format] expression.
 *
 * If set, the image argument will check that the requested image exists in the style and will
 * return either the resolved image name or `null`, depending on whether or not the image is
 * currently in the style. This validation process is synchronous and requires the image to have
 * been added to the style before requesting it in the image argument.
 */
public fun image(value: Expression<StringValue>): Expression<ImageValue?> = call("image", value)

/**
 * Returns an image type for use in `iconImage` (see
 * [SymbolLayer][org.maplibre.compose.layer.SymbolLayer]), `pattern` entries (see
 * [BackgroundLayer][org.maplibre.compose.layer.BackgroundLayer],
 * [FillLayer][org.maplibre.compose.layer.FillLayer],
 * [FillExtrusionLayer][org.maplibre.compose.layer.FillExtrusionLayer],
 * [LineLayer][org.maplibre.compose.layer.LineLayer]) and as a section in the [format] expression.
 *
 * The image argument will check that the requested image exists in the style and will return either
 * the resolved image name or `null`, depending on whether or not the image is currently in the
 * style. This validation process is synchronous and requires the image to have been added to the
 * style before requesting it in the image argument.
 */
public fun image(value: String): Expression<ImageValue?> = image(const(value))

/**
 * Returns an image type for use in `iconImage` (see
 * [SymbolLayer][org.maplibre.compose.layer.SymbolLayer]), `pattern` entries (see
 * [BackgroundLayer][org.maplibre.compose.layer.BackgroundLayer],
 * [FillLayer][org.maplibre.compose.layer.FillLayer],
 * [FillExtrusionLayer][org.maplibre.compose.layer.FillExtrusionLayer],
 * [LineLayer][org.maplibre.compose.layer.LineLayer]) and as a section in the [format] expression.
 *
 * The [ImageBitmap] will be registered with the style when it's referenced by a layer, and
 * unregistered from the style if it's no longer referenced by any layer. The pixels are read after
 * composition, so do not draw into the bitmap after passing it here. A new layer property stays
 * unset until its bitmaps are ready. When replacing an existing property, its previous value stays
 * visible until the replacement bitmaps are ready.
 *
 * @param isSdf Should be set to true if the bitmap is a
 *   [Signed Distance Field](https://docs.mapbox.com/help/troubleshooting/using-recolorable-images-in-mapbox-maps/)
 * @param stretch Stretch and content box used when a symbol layer sizes the icon to wrap its text.
 * @throws IllegalArgumentException If the bitmap has a zero width or height.
 */
public fun image(
  value: ImageBitmap,
  isSdf: Boolean = false,
  stretch: ImageStretch? = null,
): Expression<ImageValue> = call("image", BitmapLiteral.of(value, isSdf, stretch))

/**
 * Returns an image type for use in `iconImage` (see
 * [SymbolLayer][org.maplibre.compose.layer.SymbolLayer]), `pattern` entries (see
 * [BackgroundLayer][org.maplibre.compose.layer.BackgroundLayer],
 * [FillLayer][org.maplibre.compose.layer.FillLayer],
 * [FillExtrusionLayer][org.maplibre.compose.layer.FillExtrusionLayer],
 * [LineLayer][org.maplibre.compose.layer.LineLayer]) and as a section in the [format] expression.
 *
 * The [Painter] will be drawn asynchronously to an [ImageBitmap] and registered with the style when
 * it's referenced by a layer, and unregistered from the style if it's no longer referenced by any
 * layer. A new layer property stays unset until its painters are ready. When replacing an existing
 * property, its previous value stays visible until the replacement painters are ready. Painters
 * that draw identical pixels share one style image, so calling `painterResource` for the same
 * resource in several layers registers the image once.
 *
 * The painter is drawn once. Changes to state that the painter reads while drawing do not redraw
 * it. A different painter object or different arguments draw a new bitmap, so an icon that changes
 * every frame is drawn again every frame and appears late. To draw animated UI at a location on the
 * map, use [MapOverlayScope.placedAt][org.maplibre.compose.overlay.MapOverlayScope.placedAt]
 * instead.
 *
 * @param size The size to create the bitmap with. If not provided, the intrinsic size of the
 *   painter is used, or 16x16 DP if the painter has no intrinsic size.
 * @param drawAsSdf If true, will draw the image to a bitmap as a
 *   [Signed Distance Field](https://docs.mapbox.com/help/troubleshooting/using-recolorable-images-in-mapbox-maps/).
 *   Ideal for monochrome vector icons.
 * @param stretch Stretch and content box used when a symbol layer sizes the icon to wrap its text.
 * @param alpha passed to [Painter.draw]
 * @param colorFilter passed to [Painter.draw]
 * @throws IllegalArgumentException If the provided size or the painter's intrinsic size has a
 *   non-positive dimension.
 * @see Painter.draw
 */
public fun image(
  value: Painter,
  size: DpSize? = null,
  drawAsSdf: Boolean = false,
  stretch: ImageStretch? = null,
  alpha: Float = DefaultAlpha,
  colorFilter: ColorFilter? = null,
): Expression<ImageValue> =
  call(
    "image",
    PainterLiteral.of(value, size, drawAsSdf, stretch, alpha, colorFilter),
  )
