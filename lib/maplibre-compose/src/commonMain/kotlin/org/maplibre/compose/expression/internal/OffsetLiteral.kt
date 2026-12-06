package org.maplibre.compose.expression.internal

import androidx.compose.ui.geometry.Offset
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.FloatOffsetValue

/** A [Literal] representing a [Offset] value. */
internal data class OffsetLiteral private constructor(override val value: Offset) :
  Literal<FloatOffsetValue, Offset> {
  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement =
    literalArray(inLiteral, listOf(JsonPrimitive(value.x), JsonPrimitive(value.y)))

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    private val zero = OffsetLiteral(Offset.Zero)

    fun of(value: Offset): OffsetLiteral = if (value == Offset.Zero) zero else OffsetLiteral(value)
  }
}
