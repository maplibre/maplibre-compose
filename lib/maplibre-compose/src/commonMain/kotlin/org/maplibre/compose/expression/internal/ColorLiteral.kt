package org.maplibre.compose.expression.internal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.ColorValue

/** A [Literal] representing a [Color] value. */
internal data class ColorLiteral private constructor(override val value: Color) :
  Literal<ColorValue, Color> {
  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement =
    JsonPrimitive(
      value.toArgb().let {
        "rgba(${(it shr 16) and 0xFF}, ${(it shr 8) and 0xFF}, ${it and 0xFF}, ${value.alpha})"
      },
    )

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    private val black = ColorLiteral(Color.Black)
    private val white = ColorLiteral(Color.White)
    private val transparent = ColorLiteral(Color.Transparent)

    fun of(value: Color): ColorLiteral =
      when (value) {
        Color.Black -> black
        Color.White -> white
        Color.Transparent -> transparent
        else -> ColorLiteral(value)
      }
  }
}
