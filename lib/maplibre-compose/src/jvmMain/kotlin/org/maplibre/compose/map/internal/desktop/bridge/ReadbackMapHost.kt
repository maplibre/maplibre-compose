package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import java.util.concurrent.atomic.AtomicLong
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.maplibre.compose.map.internal.MapDestination
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapFrameAcquisition
import org.maplibre.compose.map.internal.MapHost
import org.maplibre.compose.map.internal.MapRenderTarget
import org.maplibre.compose.map.internal.ReadbackTarget
import org.maplibre.compose.map.internal.RenderBackendPair

/**
 * Presents a map when GPU memory cannot be shared with Compose's window context.
 *
 * MapLibre renders into an FFI offscreen target on its selected [backends] producer; each rendered
 * frame is read back into system memory and wrapped in an immutable Skia raster [Image] that draws
 * on any Compose renderer (OpenGL, Direct3D 12, ANGLE, Metal, or software) without needing
 * Compose's GPU context or locks.
 *
 * Compose redraws without a new map frame reuse the cached image.
 */
internal class ReadbackMapHost(
  override val backends: RenderBackendPair,
  private val onFirstFrame: (() -> Unit)? = null,
) : MapHost {
  private val rendererThread = MapRendererThread("maplibre-desktop-readback-renderer")
  private val targetGeneration = AtomicLong(1L)
  private var presented: PresentedImage? = null
  private var announced = false

  override fun acquireFrame(extent: MapExtent): MapFrameAcquisition =
    MapFrameAcquisition.Acquired(
      MapFrame(ReadbackTarget(backends.producer, extent, targetGeneration.get())),
    )

  override fun <T> withProducerAccess(frame: MapFrame, action: () -> T): T =
    withRendererAccess(action)

  override fun completeProducerAccess(frame: MapFrame) {
    val readback = checkNotNull(frame.readback) { "The rendered frame was not read back" }
    frame.readback = null
    val info = readback.info
    val width = info.width.toInt()
    val height = info.height.toInt()
    val stride = info.stride.toInt()
    check(width > 0 && height > 0) { "Readback produced an empty frame: ${width}x$height" }
    check(stride >= width * 4) { "Readback stride $stride is smaller than row width ${width * 4}" }
    val image =
      Image.makeRaster(
        ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL),
        readback.data,
        stride,
      )
    val previous = presented
    presented = PresentedImage(frame.target.generation, image)
    // Skia retains its own refcounted SkImage inside any recorded picture until replay finishes.
    previous?.image?.close()
    if (!announced) {
      announced = true
      onFirstFrame?.invoke()
    }
  }

  override fun completeConsumerAccess() {
    targetGeneration.incrementAndGet()
  }

  override fun <T> withRendererAccess(action: () -> T): T = rendererThread.run(action)

  override fun enqueueRenderer(action: () -> Unit): Boolean = rendererThread.post(action)

  override fun draw(
    scope: DrawScope,
    target: MapRenderTarget,
    slot: Int,
    destination: MapDestination,
  ): Boolean {
    if (target !is ReadbackTarget) return false
    val current = presented ?: return false
    if (
      current.generation != target.generation ||
        current.image.width != target.extent.physicalWidth ||
        current.image.height != target.extent.physicalHeight
    ) {
      return false
    }
    val image = current.image
    scope.drawIntoCanvas { canvas ->
      canvas.skiaCanvas.drawImageRect(
        image = image,
        src = Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
        dst =
          Rect.makeLTRB(
            destination.left.toFloat(),
            destination.top.toFloat(),
            destination.right.toFloat(),
            destination.bottom.toFloat(),
          ),
        samplingMode = SamplingMode.LINEAR,
        paint = null,
        strict = true,
      )
    }
    return true
  }

  override fun close() {
    try {
      presented?.image?.close()
      presented = null
    } finally {
      rendererThread.close()
    }
  }

  private class PresentedImage(val generation: Long, val image: Image)
}
