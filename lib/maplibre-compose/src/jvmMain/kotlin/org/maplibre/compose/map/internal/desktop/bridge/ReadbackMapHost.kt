package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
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
 * Draws a map in a Compose window it shares no GPU memory with. MapLibre renders into a texture of
 * its own on a device it chooses; each completed frame is read back into system memory and drawn as
 * a Skia raster image, which every Compose renderer accepts, the software one included.
 *
 * A frame of width x height x 4 bytes is copied three times: out of the GPU by MapLibre, into a
 * byte array by its Kotlin binding, and into the image by Skia. A GPU-backed Compose renderer then
 * uploads it. Redrawing Compose without a new map frame costs none of that.
 *
 * This host closes [rendererThread].
 */
internal class ReadbackMapHost(
  override val backends: RenderBackendPair,
  private val rendererThread: MapRendererThread,
) : MapHost {
  // Written by the thread that completes frames and read by the one that draws them. Each image is
  // immutable, so a Compose renderer that replays the draw on another thread reads stable pixels.
  @Volatile private var completed: Image? = null

  /** How many frames have been copied into images. */
  @Volatile
  var copiedFrames = 0L
    private set

  // MapLibre resizes its own texture, so one generation serves every extent.
  override fun acquireFrame(extent: MapExtent): MapFrameAcquisition =
    MapFrameAcquisition.Acquired(MapFrame(ReadbackTarget(backends.producer, extent, 1)))

  override fun <T> withProducerAccess(frame: MapFrame, action: () -> T): T =
    withRendererAccess(action)

  override fun completeProducerAccess(frame: MapFrame) {
    val pixels = checkNotNull(frame.pixels) { "The rendered frame was not read back" }
    frame.pixels = null
    val info = pixels.info
    val image =
      Image.makeRaster(
        ImageInfo(
          info.width.toInt(),
          info.height.toInt(),
          ColorType.RGBA_8888,
          ColorAlphaType.PREMUL,
        ),
        pixels.data,
        info.stride.toInt(),
      )
    copiedFrames++
    val previous = completed
    completed = image
    // Skia keeps the pixels alive for as long as a recorded draw still refers to them.
    previous?.close()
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
    val image = completed ?: return false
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
      completed?.close()
      completed = null
    } finally {
      rendererThread.close()
    }
  }
}
