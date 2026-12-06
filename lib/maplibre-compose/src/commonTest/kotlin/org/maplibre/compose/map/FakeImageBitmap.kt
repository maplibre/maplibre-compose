package org.maplibre.compose.map

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces

/** Reads as transparent black, or as [pixels] in straight-alpha ARGB when given. */
internal class FakeImageBitmap(
  override val width: Int,
  override val height: Int,
  private val pixels: IntArray? = null,
) : ImageBitmap {
  override val colorSpace: ColorSpace = ColorSpaces.Srgb
  override val hasAlpha: Boolean = true
  override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888

  var reads = 0
    private set

  override fun readPixels(
    buffer: IntArray,
    startX: Int,
    startY: Int,
    width: Int,
    height: Int,
    bufferOffset: Int,
    stride: Int,
  ) {
    reads++
    val pixels = pixels ?: return
    for (y in 0 until height) {
      for (x in 0 until width) {
        buffer[bufferOffset + y * stride + x] = pixels[(startY + y) * this.width + startX + x]
      }
    }
  }

  override fun prepareToDraw() = Unit
}
