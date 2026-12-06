package org.maplibre.compose.style

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyOpen
import org.maplibre.compose.internal.formatToString
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.internal.withImageGraphicsContext
import org.maplibre.compose.style.internal.renderPainter

/**
 * Supplies images that the loaded style uses but does not contain. Set one on
 * [MapState.missingImageResolver].
 */
@IntentionallyOpen(
  reason = ExemptionReason.API_DESIGN,
  description =
    "Functional callback interface implemented by callers supplying missing style images.",
)
public fun interface MissingImageResolver {
  /**
   * Returns the image for [MissingImageRequest.id], or null when this resolver cannot supply it.
   * Suspend while the image loads.
   *
   * The map calls this on the main thread. Switch to another dispatcher for blocking work. While a
   * call for an ID is running, the map does not call it again for that ID. Calls for different IDs
   * run at the same time, interleaved at their suspension points.
   *
   * The map adds the returned image to the loaded style. Be prepared to supply the same ID again
   * after the map discards unused images.
   *
   * If this throws an exception other than [kotlinx.coroutines.CancellationException], the map logs
   * the exception and treats the result as null. The map does not ask again for an ID that got null
   * until the style reloads or the resolver is replaced. A `CancellationException` ends the call
   * without a result; the map does not log it or remember a null result for the ID.
   *
   * A style reload or closing the map cancels the running calls of the current resolver. Replacing
   * or clearing [MapState.missingImageResolver] does not cancel calls that are already running. The
   * map stops tracking them, so a later style reload or map close does not cancel them either. The
   * map adds their results only while the style that asked for the image is still loaded.
   */
  public suspend fun resolve(request: MissingImageRequest): ResolvedStyleImage?
}

/** An image that the loaded style uses but does not contain, passed to a [MissingImageResolver]. */
public class MissingImageRequest
internal constructor(
  /** The image ID that the style references, such as the value of a symbol layer's `icon-image`. */
  public val id: String,
) {
  override fun toString(): String = "MissingImageRequest(id=$id)"
}

/**
 * A [PreparedImage] with style-image options. It belongs to no map; each command targets the style
 * loaded when submitted.
 */
@Immutable
public class ResolvedStyleImage(
  /** The image's pixels. */
  public val image: PreparedImage,
  /** Whether the pixels form a signed distance field, which a layer recolors. */
  public val sdf: Boolean = false,
  /** Stretch and content box for an icon that a symbol layer sizes to wrap its text. */
  public val stretch: ImageStretch? = null,
) {
  override fun equals(other: Any?): Boolean =
    other is ResolvedStyleImage &&
      image == other.image &&
      sdf == other.sdf &&
      stretch == other.stretch

  override fun hashCode(): Int =
    31 * (31 * image.hashCode() + sdf.hashCode()) + (stretch?.hashCode() ?: 0)

  override fun toString(): String =
    formatToString("ResolvedStyleImage", "image" to image, "sdf" to sdf, "stretch" to stretch)

  public companion object {
    /**
     * Copies [image] into a [PreparedImage] on the calling thread, so prepare large images off the
     * main thread. Later changes to [image] do not change the result. Keep and reuse the result
     * while the image is unchanged to avoid preparing another pixel copy.
     *
     * @param sdf Indicates that the pixels already form a signed distance field; it does not
     *   convert them.
     * @param stretch Defines the stretch and content box for an icon that wraps its text.
     * @throws IllegalArgumentException if [image] has a zero width or height.
     */
    public fun fromBitmap(
      image: ImageBitmap,
      sdf: Boolean = false,
      stretch: ImageStretch? = null,
    ): ResolvedStyleImage = ResolvedStyleImage(PreparedImage.fromBitmap(image), sdf, stretch)

    /**
     * Renders [painter] once for a missing-image resolver or another imperative image operation.
     *
     * Changes to the painter after this call do not update the result.
     *
     * @param density Describes the environment in which the painter draws. In Compose, pass
     *   `LocalDensity.current` from the caller's composition.
     * @param layoutDirection Describes the environment in which the painter draws. In Compose, pass
     *   `LocalLayoutDirection.current` from the caller's composition.
     * @param size In DP. When omitted, the painter's intrinsic pixel size is used, falling back to
     *   16 by 16 DP.
     * @param drawAsSdf Converts the rendered pixels to a signed distance field for monochrome
     *   icons.
     * @param alpha Passed to [Painter.draw].
     * @param colorFilter Passed to [Painter.draw].
     * @throws IllegalArgumentException if the size has a non-positive dimension.
     */
    public suspend fun fromPainter(
      painter: Painter,
      density: Density,
      layoutDirection: LayoutDirection,
      size: DpSize? = null,
      drawAsSdf: Boolean = false,
      stretch: ImageStretch? = null,
      alpha: Float = DefaultAlpha,
      colorFilter: ColorFilter? = null,
    ): ResolvedStyleImage = withImageGraphicsContext { graphicsContext ->
      ResolvedStyleImage(
        image =
          prepareInEngineContext(
            renderPainter(
              painter,
              graphicsContext,
              density,
              layoutDirection,
              size,
              drawAsSdf,
              alpha,
              colorFilter,
            ),
          ),
        sdf = drawAsSdf,
        stretch = stretch,
      )
    }
  }
}
