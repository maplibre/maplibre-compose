package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.StringValue

/** A [Literal] representing a [String] value. */
internal data class StringLiteral private constructor(override val value: String) :
  Literal<StringValue, String> {
  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement =
    JsonPrimitive(value)

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    private val empty = StringLiteral("")

    fun of(value: String): StringLiteral = if (value.isEmpty()) empty else StringLiteral(value)
  }
}
