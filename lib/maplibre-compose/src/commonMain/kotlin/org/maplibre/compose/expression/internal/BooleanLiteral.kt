package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.BooleanValue

/** A [Literal] representing a [Boolean] value. */
internal data class BooleanLiteral private constructor(override val value: Boolean) :
  Literal<BooleanValue, Boolean> {
  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement =
    JsonPrimitive(value)

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    private val True: BooleanLiteral = BooleanLiteral(true)
    private val False: BooleanLiteral = BooleanLiteral(false)

    fun of(value: Boolean): BooleanLiteral = if (value) True else False
  }
}
