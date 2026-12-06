package org.maplibre.compose.expressions.ast

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.value.DpPaddingValue
import org.maplibre.compose.util.DpPadding

/** A [Literal] representing a [DpPadding] value. */
internal data class DpPaddingLiteral private constructor(override val value: DpPadding) :
  Literal<DpPaddingValue, DpPadding> {
  // Style order is top, right, bottom, left.
  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement =
    literalArray(
      inLiteral,
      listOf(
        JsonPrimitive(value.top.value),
        JsonPrimitive(value.right.value),
        JsonPrimitive(value.bottom.value),
        JsonPrimitive(value.left.value),
      ),
    )

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    private val zero = DpPaddingLiteral(DpPadding.Zero)

    fun of(value: DpPadding): DpPaddingLiteral =
      if (value == DpPadding.Zero) zero else DpPaddingLiteral(value)
  }
}
