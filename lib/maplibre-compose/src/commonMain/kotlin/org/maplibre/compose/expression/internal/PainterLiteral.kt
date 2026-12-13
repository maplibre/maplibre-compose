package org.maplibre.compose.expression.internal

import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.ExpressionNode
import org.maplibre.compose.expression.value.StringValue
import org.maplibre.compose.style.ImageStretch
import org.maplibre.compose.style.internal.validatePainterSize

/**
 * An [Expression] representing a [Painter] value, which will be drawn to a bitmap and loaded as an
 * image into the style upon compilation.
 */
internal data class PainterLiteral
private constructor(
  val value: Painter,
  val size: DpSize?,
  val sdf: Boolean,
  val stretch: ImageStretch?,
  val alpha: Float,
  val colorFilter: ColorFilter?,
) : ExpressionNode<StringValue> {
  override fun compile(context: ExpressionContext): JsonElement =
    JsonPrimitive(context.resolvePainter(this))

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    fun of(
      value: Painter,
      size: DpSize?,
      drawAsSdf: Boolean,
      stretch: ImageStretch?,
      alpha: Float = DefaultAlpha,
      colorFilter: ColorFilter? = null,
    ): PainterLiteral {
      validatePainterSize(value, size)
      return PainterLiteral(value, size, drawAsSdf, stretch, alpha, colorFilter)
    }
  }
}
