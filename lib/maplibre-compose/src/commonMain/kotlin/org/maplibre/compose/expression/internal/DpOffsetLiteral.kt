package org.maplibre.compose.expression.internal

import androidx.compose.ui.unit.DpOffset
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.DpOffsetValue

/** A [Literal] representing a [DpOffset] value. */
internal data class DpOffsetLiteral private constructor(override val value: DpOffset) :
  Literal<DpOffsetValue, DpOffset> {
  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement =
    literalArray(inLiteral, listOf(JsonPrimitive(value.x.value), JsonPrimitive(value.y.value)))

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    private val zero = DpOffsetLiteral(DpOffset.Zero)

    fun of(value: DpOffset): DpOffsetLiteral =
      if (value == DpOffset.Zero) zero else DpOffsetLiteral(value)
  }
}
