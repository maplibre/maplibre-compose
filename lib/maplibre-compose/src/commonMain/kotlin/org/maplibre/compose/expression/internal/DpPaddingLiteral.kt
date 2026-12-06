package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.DpPaddingValue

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
