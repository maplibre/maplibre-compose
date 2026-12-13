package org.maplibre.compose.expression.internal

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.ExpressionNode
import org.maplibre.compose.expression.value.StringValue
import org.maplibre.compose.style.ImageStretch

/**
 * An [Expression] representing an [ImageBitmap] value, which will be loaded as an image into the
 * style upon compilation.
 */
internal data class BitmapLiteral
private constructor(
  val value: ImageBitmap,
  val sdf: Boolean,
  val stretch: ImageStretch?,
) : ExpressionNode<StringValue> {
  override fun compile(context: ExpressionContext): JsonElement =
    JsonPrimitive(context.resolveBitmap(this))

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    fun of(value: ImageBitmap, isSdf: Boolean, stretch: ImageStretch?): BitmapLiteral {
      require(value.width > 0 && value.height > 0) {
        "Bitmap image size must have positive width and height, but was " +
          "${value.width}x${value.height}."
      }
      return BitmapLiteral(value, isSdf, stretch)
    }
  }
}
